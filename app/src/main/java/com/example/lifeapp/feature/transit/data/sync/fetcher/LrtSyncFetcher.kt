package com.example.lifeapp.feature.transit.data.sync.fetcher

import androidx.room.withTransaction
import com.example.lifeapp.data.local.AppDatabase
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitSyncStateEntity
import com.example.lifeapp.feature.transit.data.remote.mtr.MtrOpenDataApiService
import com.example.lifeapp.feature.transit.data.sync.OperatorSyncResult
import com.example.lifeapp.feature.transit.data.sync.PendingRetryPlan
import com.example.lifeapp.feature.transit.data.sync.SyncMode
import com.example.lifeapp.feature.transit.data.sync.TransitDatasets
import com.example.lifeapp.feature.transit.data.sync.TransitRetryPolicy
import com.example.lifeapp.feature.transit.data.sync.TransitSyncStatus
import com.example.lifeapp.feature.transit.data.sync.util.CsvParser
import com.example.lifeapp.feature.transit.data.sync.util.RateLimitedExecutor
import com.example.lifeapp.feature.transit.data.sync.util.TransitKeyUtils
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sync fetcher for Light Rail (`LRT`) using the official static monthly CSV dataset:
 * - `https://opendata.mtr.com.hk/data/light_rail_routes_and_stops.csv`
 *
 * Key schema notes:
 * - `service_type` is `"1"`, `bound` / `api_bound` are `"1"` or `"2"`.
 * - `stop_id` stores the numeric `Stop ID` required by the Light Rail Next Train API
 *   (`getSchedule?station_id=600`), while `stop_code` stores the 3-letter `Stop Code` (e.g. `SAS`).
 * - Preserves duplicate `(Line Code, Direction, Stop ID)` rows (`507/2/140`, `751/1/550`,
 *   `761P/2/550`) because `transit_route_stop` uses `seq` in its primary key.
 * - Marks circular routes `705` (anti-clockwise) and `706` (clockwise) with `is_circular = true`.
 */
@Singleton
class LrtSyncFetcher @Inject constructor(
    private val apiService: MtrOpenDataApiService,
    private val database: AppDatabase,
    private val routeDao: TransitRouteDao,
    private val stopDao: TransitStopDao,
    private val routeStopDao: TransitRouteStopDao,
    private val syncStateDao: TransitSyncStateDao,
    private val rateLimitedExecutor: RateLimitedExecutor
) : OperatorSyncFetcher {

    override val operatorCode: String = OPERATOR_CODE

    internal data class ParsedLrtData(
        val routes: List<TransitRouteEntity>,
        val stops: List<TransitStopEntity>,
        val routeStops: List<TransitRouteStopEntity>
    )

    private sealed interface FetchOutcome<out T> {
        data class Loaded<T>(
            val data: T,
            val remoteTimestamp: String?,
            val etag: String?
        ) : FetchOutcome<T>

        data object NotModified : FetchOutcome<Nothing>

        data class Failed(
            val message: String,
            val retryable: Boolean
        ) : FetchOutcome<Nothing>
    }

    override suspend fun sync(
        mode: SyncMode,
        syncStartAt: Long,
        onProgress: (String) -> Unit
    ): OperatorSyncResult {
        val prevRoutesState = syncStateDao.get(operatorCode, TransitDatasets.ROUTES)
        val prevStopsState = syncStateDao.get(operatorCode, TransitDatasets.STOPS)
        val prevRouteStopsState = syncStateDao.get(operatorCode, TransitDatasets.ROUTE_STOPS)

        return syncCsv(
            mode = mode,
            syncStartAt = syncStartAt,
            prevRoutesState = prevRoutesState,
            prevStopsState = prevStopsState,
            prevRouteStopsState = prevRouteStopsState,
            maxAttempts = LRT_MAX_ATTEMPTS,
            isFinalRetry = false,
            onProgress = onProgress
        )
    }

    override suspend fun retryPending(
        plan: PendingRetryPlan,
        mode: SyncMode,
        onProgress: (String) -> Unit
    ): OperatorSyncResult? {
        if (plan !is PendingRetryPlan.Lrt) return null
        return syncCsv(
            mode = mode,
            syncStartAt = plan.syncStartAt,
            prevRoutesState = plan.prevRoutesState,
            prevStopsState = plan.prevStopsState,
            prevRouteStopsState = plan.prevRouteStopsState,
            maxAttempts = LRT_FINAL_RETRY_ATTEMPTS,
            isFinalRetry = true,
            onProgress = onProgress
        )
    }

    private suspend fun syncCsv(
        mode: SyncMode,
        syncStartAt: Long,
        prevRoutesState: TransitSyncStateEntity?,
        prevStopsState: TransitSyncStateEntity?,
        prevRouteStopsState: TransitSyncStateEntity?,
        maxAttempts: Int,
        isFinalRetry: Boolean,
        onProgress: (String) -> Unit
    ): OperatorSyncResult {
        markSyncing(TransitDatasets.ROUTES, prevRoutesState, syncStartAt)
        markSyncing(TransitDatasets.STOPS, prevStopsState, syncStartAt)
        markSyncing(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt)

        val prefix = if (isFinalRetry) "重試LRT" else "LRT"
        onProgress("$prefix 路綫及車站")

        val sharedEtag = prevRoutesState?.etag?.takeIf {
            it.isNotBlank() &&
                it == prevStopsState?.etag &&
                it == prevRouteStopsState?.etag
        }
        val canConditionalGet = mode == SyncMode.ONGOING_SYNC && sharedEtag != null
        val ifNoneMatch = if (canConditionalGet) sharedEtag else null

        // Download and parse OUTSIDE any DB write transaction so existing rows stay 100% visible.
        val outcome = try {
            val response = rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = 1,
                maxAttempts = maxAttempts,
                baseDelayMs = LRT_BASE_RETRY_DELAY_MS,
                maxDelayMs = LRT_MAX_RETRY_DELAY_MS,
                jitterMaxMs = LRT_RETRY_JITTER_MS,
                onRetry = { attempt, statusCode, waitMs ->
                    val seconds = waitMs / 1000L
                    val tag = if (statusCode > 0) "$statusCode" else "重試"
                    onProgress("$prefix $tag ${seconds}s $attempt/${(maxAttempts - 1).coerceAtLeast(1)}")
                }
            ) {
                apiService.getLightRailRoutesAndStops(ifNoneMatch)
            }

            when {
                response.code() == 304 && canConditionalGet -> {
                    response.body()?.close()
                    FetchOutcome.NotModified
                }
                response.isSuccessful -> {
                    val rawCsv = response.body()?.use { it.string() }
                        ?: return finalizeFailure(
                            syncStartAt = syncStartAt,
                            prevRoutesState = prevRoutesState,
                            prevStopsState = prevStopsState,
                            prevRouteStopsState = prevRouteStopsState,
                            message = "回應內容為空",
                            retryable = true,
                            isFinalRetry = isFinalRetry
                        )
                    if (rawCsv.isBlank()) {
                        return finalizeFailure(
                            syncStartAt = syncStartAt,
                            prevRoutesState = prevRoutesState,
                            prevStopsState = prevStopsState,
                            prevRouteStopsState = prevRouteStopsState,
                            message = "CSV 內容為空",
                            retryable = true,
                            isFinalRetry = isFinalRetry
                        )
                    }
                    val lastModified = response.headers()["Last-Modified"]?.trim()?.ifBlank { null }
                    val etag = response.headers()["ETag"]?.trim()?.ifBlank { null }
                    val parsed = parseCsv(
                        rawCsv = rawCsv,
                        syncStartAt = syncStartAt,
                        sourceTimestamp = lastModified
                    )
                    FetchOutcome.Loaded(data = parsed, remoteTimestamp = lastModified, etag = etag)
                }
                else -> {
                    response.errorBody()?.close()
                    val code = response.code()
                    FetchOutcome.Failed(
                        message = "HTTP $code ${response.message()}".trim(),
                        retryable = TransitRetryPolicy.isRetryableHttpCode(code)
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            FetchOutcome.Failed(
                message = e.localizedMessage?.takeIf { it.isNotBlank() } ?: "CSV 格式異常",
                retryable = false
            )
        } catch (e: Exception) {
            FetchOutcome.Failed(
                message = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName,
                retryable = true
            )
        }

        if (outcome is FetchOutcome.Failed) {
            return finalizeFailure(
                syncStartAt = syncStartAt,
                prevRoutesState = prevRoutesState,
                prevStopsState = prevStopsState,
                prevRouteStopsState = prevRouteStopsState,
                message = outcome.message,
                retryable = outcome.retryable,
                isFinalRetry = isFinalRetry
            )
        }

        onProgress("$prefix 寫入DB")
        val errors = mutableListOf<String>()
        var routeCount = prevRoutesState?.rowCount ?: 0
        var stopCount = prevStopsState?.rowCount ?: 0
        var routeStopCount = prevRouteStopsState?.rowCount ?: 0

        database.withTransaction {
            when (outcome) {
                is FetchOutcome.Loaded -> {
                    val routeStaleResult = routeDao.replaceOperatorRoutes(
                        operatorCode = operatorCode,
                        routes = outcome.data.routes,
                        cutoffSyncedAt = syncStartAt,
                        minKeepRatio = MIN_KEEP_RATIO,
                        chunkSize = CHUNK_SIZE
                    )
                    if (routeStaleResult == -1) {
                        val msg = "路線數量異常下降 (${outcome.data.routes.size} < 舊資料 50%)，已保留舊資料"
                        errors += "ROUTES: $msg"
                        saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg)
                    } else {
                        routeCount = outcome.data.routes.size
                        saveSuccess(
                            dataset = TransitDatasets.ROUTES,
                            syncStartAt = syncStartAt,
                            remoteTimestamp = outcome.remoteTimestamp,
                            etag = outcome.etag,
                            rowCount = routeCount
                        )
                    }

                    val stopStaleResult = stopDao.replaceOperatorStops(
                        operatorCode = operatorCode,
                        stops = outcome.data.stops,
                        cutoffSyncedAt = syncStartAt,
                        hardDeleteStale = false,
                        minKeepRatio = MIN_KEEP_RATIO,
                        chunkSize = CHUNK_SIZE
                    )
                    if (stopStaleResult == -1) {
                        val msg = "車站數量異常下降 (${outcome.data.stops.size} < 舊資料 50%)，已保留舊資料"
                        errors += "STOPS: $msg"
                        saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, msg)
                    } else {
                        stopCount = outcome.data.stops.size
                        saveSuccess(
                            dataset = TransitDatasets.STOPS,
                            syncStartAt = syncStartAt,
                            remoteTimestamp = outcome.remoteTimestamp,
                            etag = outcome.etag,
                            rowCount = stopCount
                        )
                    }

                    val routeStopStaleResult = routeStopDao.replaceOperatorRouteStops(
                        operatorCode = operatorCode,
                        routeStops = outcome.data.routeStops,
                        cutoffSyncedAt = syncStartAt,
                        minKeepRatio = MIN_KEEP_RATIO,
                        chunkSize = CHUNK_SIZE
                    )
                    if (routeStopStaleResult == -1) {
                        val msg = "站序數量異常下降 (${outcome.data.routeStops.size} < 舊資料 50%)，已保留舊資料"
                        errors += "ROUTE_STOPS: $msg"
                        saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, msg)
                    } else {
                        routeStopCount = outcome.data.routeStops.size
                        saveSuccess(
                            dataset = TransitDatasets.ROUTE_STOPS,
                            syncStartAt = syncStartAt,
                            remoteTimestamp = outcome.remoteTimestamp,
                            etag = outcome.etag,
                            rowCount = routeStopCount
                        )
                    }
                }
                is FetchOutcome.NotModified -> {
                    saveSuccess(
                        dataset = TransitDatasets.ROUTES,
                        syncStartAt = syncStartAt,
                        remoteTimestamp = prevRoutesState?.remoteTimestamp,
                        etag = prevRoutesState?.etag,
                        rowCount = prevRoutesState?.rowCount ?: 0
                    )
                    saveSuccess(
                        dataset = TransitDatasets.STOPS,
                        syncStartAt = syncStartAt,
                        remoteTimestamp = prevStopsState?.remoteTimestamp,
                        etag = prevStopsState?.etag,
                        rowCount = prevStopsState?.rowCount ?: 0
                    )
                    saveSuccess(
                        dataset = TransitDatasets.ROUTE_STOPS,
                        syncStartAt = syncStartAt,
                        remoteTimestamp = prevRouteStopsState?.remoteTimestamp,
                        etag = prevRouteStopsState?.etag,
                        rowCount = prevRouteStopsState?.rowCount ?: 0
                    )
                }
                is FetchOutcome.Failed -> Unit
            }
        }

        val summary = "LRT: routes=$routeCount, stops=$stopCount, routeStops=$routeStopCount"
        return if (errors.isEmpty()) {
            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = true,
                summary = summary,
                recoveredByRetry = isFinalRetry
            )
        } else {
            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = summary,
                errorMessage = errors.joinToString("; "),
                retryPlan = null,
                hasRetryableFailures = false
            )
        }
    }

    private suspend fun finalizeFailure(
        syncStartAt: Long,
        prevRoutesState: TransitSyncStateEntity?,
        prevStopsState: TransitSyncStateEntity?,
        prevRouteStopsState: TransitSyncStateEntity?,
        message: String,
        retryable: Boolean,
        isFinalRetry: Boolean
    ): OperatorSyncResult {
        database.withTransaction {
            saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, message)
            saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, message)
            saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, message)
        }
        val retryPlan = if (!isFinalRetry && retryable) {
            PendingRetryPlan.Lrt(
                syncStartAt = syncStartAt,
                prevRoutesState = prevRoutesState,
                prevStopsState = prevStopsState,
                prevRouteStopsState = prevRouteStopsState
            )
        } else null
        return OperatorSyncResult(
            operatorCode = operatorCode,
            succeeded = false,
            summary = "LRT: failed",
            errorMessage = message,
            retryPlan = retryPlan,
            hasRetryableFailures = retryable
        )
    }

    private suspend fun markSyncing(
        dataset: String,
        previous: TransitSyncStateEntity?,
        attemptAt: Long
    ) {
        syncStateDao.upsert(
            TransitSyncStateEntity(
                operatorCode = operatorCode,
                dataset = dataset,
                status = TransitSyncStatus.SYNCING,
                lastSuccessAt = previous?.lastSuccessAt,
                lastAttemptAt = attemptAt,
                remoteTimestamp = previous?.remoteTimestamp,
                etag = previous?.etag,
                rowCount = previous?.rowCount ?: 0,
                lastError = previous?.lastError
            )
        )
    }

    private suspend fun saveSuccess(
        dataset: String,
        syncStartAt: Long,
        remoteTimestamp: String?,
        etag: String?,
        rowCount: Int
    ) {
        syncStateDao.upsert(
            TransitSyncStateEntity(
                operatorCode = operatorCode,
                dataset = dataset,
                status = TransitSyncStatus.SUCCESS,
                lastSuccessAt = syncStartAt,
                lastAttemptAt = syncStartAt,
                remoteTimestamp = remoteTimestamp,
                etag = etag,
                rowCount = rowCount,
                lastError = null
            )
        )
    }

    private suspend fun saveFailed(
        dataset: String,
        previous: TransitSyncStateEntity?,
        attemptAt: Long,
        error: String
    ) {
        syncStateDao.upsert(
            TransitSyncStateEntity(
                operatorCode = operatorCode,
                dataset = dataset,
                status = TransitSyncStatus.FAILED,
                lastSuccessAt = previous?.lastSuccessAt,
                lastAttemptAt = attemptAt,
                remoteTimestamp = previous?.remoteTimestamp,
                etag = previous?.etag,
                rowCount = previous?.rowCount ?: 0,
                lastError = error
            )
        )
    }

    companion object {
        const val OPERATOR_CODE = "LRT"
        private const val MODE_LIGHT_RAIL = "LIGHT_RAIL"
        private const val SERVICE_TYPE_DEFAULT = "1"
        private const val HOST = "opendata.mtr.com.hk"
        private const val MIN_KEEP_RATIO = 0.5
        private const val CHUNK_SIZE = 500
        private const val LRT_MAX_ATTEMPTS = 3
        private const val LRT_FINAL_RETRY_ATTEMPTS = 2
        private const val LRT_BASE_RETRY_DELAY_MS = 2_000L
        private const val LRT_MAX_RETRY_DELAY_MS = 10_000L
        private const val LRT_RETRY_JITTER_MS = 500L

        private val CIRCULAR_ROUTE_DESCRIPTIONS = mapOf(
            "705" to ("天水圍循環線（逆時針）" to "Tin Shui Wai Circular (Anti-clockwise)"),
            "706" to ("天水圍循環線（順時針）" to "Tin Shui Wai Circular (Clockwise)")
        )

        private val REQUIRED_HEADERS = listOf(
            "Line Code",
            "Direction",
            "Stop Code",
            "Stop ID",
            "Chinese Name",
            "English Name",
            "Sequence"
        )

        private data class RawLrtRow(
            val routeNo: String,
            val direction: String,
            val stopCode: String,
            val stopId: String,
            val nameTc: String,
            val nameEn: String,
            val seq: Int
        )

        private fun buildHeaderIndex(headerRow: List<String>): Map<String, Int> {
            val indexMap = headerRow.mapIndexed { index, name ->
                name.trim().uppercase() to index
            }.toMap()
            val missing = REQUIRED_HEADERS.filterNot { it.uppercase() in indexMap }
            if (missing.isNotEmpty()) {
                throw IllegalArgumentException("light_rail_routes_and_stops.csv 缺少欄位: ${missing.joinToString(", ")}")
            }
            return indexMap
        }

        private fun List<String>.col(indexMap: Map<String, Int>, name: String): String {
            val idx = indexMap[name.uppercase()] ?: return ""
            return getOrNull(idx)?.trim().orEmpty()
        }

        internal fun parseCsv(
            rawCsv: String,
            syncStartAt: Long,
            sourceTimestamp: String? = null
        ): ParsedLrtData {
            val rows = CsvParser.parse(rawCsv)
            if (rows.size < 2) {
                throw IllegalArgumentException("light_rail_routes_and_stops.csv 無路線及車站資料")
            }
            val idx = buildHeaderIndex(rows.first())
            val rawRows = mutableListOf<RawLrtRow>()

            for (row in rows.drop(1)) {
                val routeNo = row.col(idx, "Line Code").uppercase()
                val direction = row.col(idx, "Direction")
                val stopCode = row.col(idx, "Stop Code").uppercase()
                val stopId = row.col(idx, "Stop ID")
                val seq = row.col(idx, "Sequence").toDoubleOrNull()?.toInt()
                if (routeNo.isEmpty() || direction.isEmpty() || stopCode.isEmpty() ||
                    stopId.isEmpty() || seq == null
                ) {
                    continue
                }

                rawRows += RawLrtRow(
                    routeNo = routeNo,
                    direction = direction,
                    stopCode = stopCode,
                    stopId = stopId,
                    nameTc = row.col(idx, "Chinese Name"),
                    nameEn = row.col(idx, "English Name"),
                    seq = seq
                )
            }

            if (rawRows.isEmpty()) {
                throw IllegalArgumentException("light_rail_routes_and_stops.csv 解析後無有效資料")
            }

            val stopsById = LinkedHashMap<String, TransitStopEntity>()
            for (raw in rawRows) {
                if (raw.stopId !in stopsById) {
                    stopsById[raw.stopId] = TransitStopEntity(
                        operatorCode = OPERATOR_CODE,
                        stopId = raw.stopId,
                        stopCode = raw.stopCode,
                        mode = MODE_LIGHT_RAIL,
                        nameTc = raw.nameTc,
                        nameEn = raw.nameEn,
                        locationTc = null,
                        locationEn = null,
                        lat = null,
                        lng = null,
                        enabled = true,
                        remarksTc = null,
                        remarksEn = null,
                        sourceTimestamp = sourceTimestamp,
                        syncedAt = syncStartAt
                    )
                }
            }

            val groupedByRoute = rawRows.groupBy { it.routeNo to it.direction }
            val routes = mutableListOf<TransitRouteEntity>()
            val routeStops = mutableListOf<TransitRouteStopEntity>()

            for ((key, groupRows) in groupedByRoute) {
                val (routeNo, direction) = key
                val ordered = groupRows.sortedBy { it.seq }
                val first = ordered.first()
                val last = ordered.last()
                val circularDesc = CIRCULAR_ROUTE_DESCRIPTIONS[routeNo]

                routes += TransitRouteEntity(
                    operatorCode = OPERATOR_CODE,
                    routeNo = routeNo,
                    bound = direction,
                    serviceType = SERVICE_TYPE_DEFAULT,
                    mode = MODE_LIGHT_RAIL,
                    region = null,
                    apiRouteId = routeNo,
                    apiBound = direction,
                    lineRef = null,
                    origTc = first.nameTc,
                    origEn = first.nameEn,
                    destTc = last.nameTc,
                    destEn = last.nameEn,
                    descTc = circularDesc?.first,
                    descEn = circularDesc?.second,
                    remarksTc = null,
                    remarksEn = null,
                    isCircular = circularDesc != null,
                    isOvernight = false,
                    isSpecial = false,
                    searchKey = TransitKeyUtils.buildSearchKey(routeNo),
                    sortKey = TransitKeyUtils.buildSortKey(routeNo),
                    sourceTimestamp = sourceTimestamp,
                    syncedAt = syncStartAt
                )

                // Preserve duplicate (Line Code, Direction, Stop ID) entries via seq PK.
                for (row in ordered) {
                    routeStops += TransitRouteStopEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = routeNo,
                        bound = direction,
                        serviceType = SERVICE_TYPE_DEFAULT,
                        seq = row.seq,
                        stopId = row.stopId,
                        stopNameOverrideTc = null,
                        stopNameOverrideEn = null,
                        fareWeekday = null,
                        fareHoliday = null,
                        observeOnly = false,
                        sourceTimestamp = sourceTimestamp,
                        syncedAt = syncStartAt
                    )
                }
            }

            val dedupedRoutes = routes.distinctBy { it.routeKey }
            val dedupedRouteStops = routeStops.distinctBy {
                "${it.routeNo}|${it.bound}|${it.serviceType}|${it.seq}"
            }

            return ParsedLrtData(
                routes = dedupedRoutes,
                stops = stopsById.values.toList(),
                routeStops = dedupedRouteStops
            )
        }
    }
}
