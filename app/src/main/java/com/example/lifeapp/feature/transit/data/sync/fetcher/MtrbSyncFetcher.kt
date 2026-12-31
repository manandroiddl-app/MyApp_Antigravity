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
import okhttp3.ResponseBody
import retrofit2.Response
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sync fetcher for MTR Bus (`MTRB`) using the official static monthly CSV datasets:
 * - `https://opendata.mtr.com.hk/data/mtr_bus_routes.csv`
 * - `https://opendata.mtr.com.hk/data/mtr_bus_stops.csv`
 *
 * Key schema notes:
 * - Uses `REFERENCE_ID` as `service_type` (0 collisions vs 94 collisions on `ROUTE_ID`).
 * - `LINE_UP` emits `bound = "O"` (`api_bound = "UP"`); non-circular `LINE_DOWN` emits
 *   `bound = "I"` (`api_bound = "DOWN"`).
 * - Resolves the 12 conflicting `STATION_ID` names by preferring the main-route entry
 *   (`REFERENCE_ID == ROUTE_ID`) in `transit_stop` and populating `stop_name_override_*`
 *   on `transit_route_stop` whenever a variant uses a different label.
 */
@Singleton
class MtrbSyncFetcher @Inject constructor(
    private val apiService: MtrOpenDataApiService,
    private val database: AppDatabase,
    private val routeDao: TransitRouteDao,
    private val stopDao: TransitStopDao,
    private val routeStopDao: TransitRouteStopDao,
    private val syncStateDao: TransitSyncStateDao,
    private val rateLimitedExecutor: RateLimitedExecutor
) : OperatorSyncFetcher {

    override val operatorCode: String = OPERATOR_CODE

    internal data class ParsedMtrbStops(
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

        return syncDatasets(
            datasets = setOf(TransitDatasets.ROUTES, TransitDatasets.STOPS, TransitDatasets.ROUTE_STOPS),
            mode = mode,
            syncStartAt = syncStartAt,
            prevRoutesState = prevRoutesState,
            prevStopsState = prevStopsState,
            prevRouteStopsState = prevRouteStopsState,
            maxAttempts = MTRB_MAX_ATTEMPTS,
            isFinalRetry = false,
            onProgress = onProgress
        )
    }

    override suspend fun retryPending(
        plan: PendingRetryPlan,
        mode: SyncMode,
        onProgress: (String) -> Unit
    ): OperatorSyncResult? {
        if (plan !is PendingRetryPlan.Mtrb || plan.failedDatasets.isEmpty()) return null
        return syncDatasets(
            datasets = plan.failedDatasets,
            mode = mode,
            syncStartAt = plan.syncStartAt,
            prevRoutesState = plan.prevRoutesState,
            prevStopsState = plan.prevStopsState,
            prevRouteStopsState = plan.prevRouteStopsState,
            maxAttempts = MTRB_FINAL_RETRY_ATTEMPTS,
            isFinalRetry = true,
            onProgress = onProgress
        )
    }

    private suspend fun syncDatasets(
        datasets: Set<String>,
        mode: SyncMode,
        syncStartAt: Long,
        prevRoutesState: TransitSyncStateEntity?,
        prevStopsState: TransitSyncStateEntity?,
        prevRouteStopsState: TransitSyncStateEntity?,
        maxAttempts: Int,
        isFinalRetry: Boolean,
        onProgress: (String) -> Unit
    ): OperatorSyncResult {
        val fetchRoutes = TransitDatasets.ROUTES in datasets
        val fetchStopsFile = TransitDatasets.STOPS in datasets || TransitDatasets.ROUTE_STOPS in datasets

        if (fetchRoutes) markSyncing(TransitDatasets.ROUTES, prevRoutesState, syncStartAt)
        if (TransitDatasets.STOPS in datasets) markSyncing(TransitDatasets.STOPS, prevStopsState, syncStartAt)
        if (TransitDatasets.ROUTE_STOPS in datasets) markSyncing(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt)

        val prefix = if (isFinalRetry) "重試MTRB" else "MTRB"

        // All HTTP downloads & CSV parsing happen OUTSIDE any DB write transaction so existing
        // Room rows stay 100% visible throughout the refresh.
        val routesOutcome = if (fetchRoutes) {
            onProgress("$prefix 路線")
            val ifNoneMatch = if (mode == SyncMode.ONGOING_SYNC) prevRoutesState?.etag else null
            fetchCsv(
                label = "$prefix 路線",
                ifNoneMatch = ifNoneMatch,
                allowNotModified = prevRoutesState != null && ifNoneMatch != null,
                maxAttempts = maxAttempts,
                onProgress = onProgress,
                call = { header -> apiService.getMtrBusRoutes(header) },
                parse = { rawCsv, lastModified ->
                    parseRoutesCsv(rawCsv = rawCsv, syncStartAt = syncStartAt, sourceTimestamp = lastModified)
                }
            )
        } else null

        val stopsOutcome = if (fetchStopsFile) {
            onProgress("$prefix 車站")
            val canConditionalGet = mode == SyncMode.ONGOING_SYNC &&
                prevStopsState != null &&
                prevRouteStopsState != null &&
                !prevStopsState.etag.isNullOrBlank() &&
                prevStopsState.etag == prevRouteStopsState.etag
            val ifNoneMatch = if (canConditionalGet) prevStopsState?.etag else null
            fetchCsv(
                label = "$prefix 車站",
                ifNoneMatch = ifNoneMatch,
                allowNotModified = canConditionalGet,
                maxAttempts = maxAttempts,
                onProgress = onProgress,
                call = { header -> apiService.getMtrBusStops(header) },
                parse = { rawCsv, lastModified ->
                    parseStopsCsv(rawCsv = rawCsv, syncStartAt = syncStartAt, sourceTimestamp = lastModified)
                }
            )
        } else null

        onProgress("$prefix 寫入DB")
        val errors = mutableListOf<String>()
        val retryableFailedDatasets = linkedSetOf<String>()
        var routeCount = prevRoutesState?.rowCount ?: 0
        var stopCount = prevStopsState?.rowCount ?: 0
        var routeStopCount = prevRouteStopsState?.rowCount ?: 0

        database.withTransaction {
            when (routesOutcome) {
                is FetchOutcome.Loaded -> {
                    val staleResult = routeDao.replaceOperatorRoutes(
                        operatorCode = operatorCode,
                        routes = routesOutcome.data,
                        cutoffSyncedAt = syncStartAt,
                        minKeepRatio = MIN_KEEP_RATIO,
                        chunkSize = CHUNK_SIZE
                    )
                    if (staleResult == -1) {
                        val msg = "路線數量異常下降 (${routesOutcome.data.size} < 舊資料 50%)，已保留舊資料"
                        errors += "ROUTES: $msg"
                        saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg)
                    } else {
                        routeCount = routesOutcome.data.size
                        saveSuccess(
                            dataset = TransitDatasets.ROUTES,
                            syncStartAt = syncStartAt,
                            remoteTimestamp = routesOutcome.remoteTimestamp,
                            etag = routesOutcome.etag,
                            rowCount = routeCount
                        )
                    }
                }
                is FetchOutcome.NotModified -> {
                    val prev = prevRoutesState
                    saveSuccess(
                        dataset = TransitDatasets.ROUTES,
                        syncStartAt = syncStartAt,
                        remoteTimestamp = prev?.remoteTimestamp,
                        etag = prev?.etag,
                        rowCount = prev?.rowCount ?: 0
                    )
                }
                is FetchOutcome.Failed -> {
                    errors += "ROUTES: ${routesOutcome.message}"
                    if (routesOutcome.retryable) retryableFailedDatasets += TransitDatasets.ROUTES
                    saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, routesOutcome.message)
                }
                null -> Unit
            }

            when (stopsOutcome) {
                is FetchOutcome.Loaded -> {
                    val stopStaleResult = stopDao.replaceOperatorStops(
                        operatorCode = operatorCode,
                        stops = stopsOutcome.data.stops,
                        cutoffSyncedAt = syncStartAt,
                        hardDeleteStale = false,
                        minKeepRatio = MIN_KEEP_RATIO,
                        chunkSize = CHUNK_SIZE
                    )
                    if (stopStaleResult == -1) {
                        val msg = "車站數量異常下降 (${stopsOutcome.data.stops.size} < 舊資料 50%)，已保留舊資料"
                        errors += "STOPS: $msg"
                        saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, msg)
                    } else {
                        stopCount = stopsOutcome.data.stops.size
                        saveSuccess(
                            dataset = TransitDatasets.STOPS,
                            syncStartAt = syncStartAt,
                            remoteTimestamp = stopsOutcome.remoteTimestamp,
                            etag = stopsOutcome.etag,
                            rowCount = stopCount
                        )
                    }

                    val routeStopStaleResult = routeStopDao.replaceOperatorRouteStops(
                        operatorCode = operatorCode,
                        routeStops = stopsOutcome.data.routeStops,
                        cutoffSyncedAt = syncStartAt,
                        minKeepRatio = MIN_KEEP_RATIO,
                        chunkSize = CHUNK_SIZE
                    )
                    if (routeStopStaleResult == -1) {
                        val msg = "站序數量異常下降 (${stopsOutcome.data.routeStops.size} < 舊資料 50%)，已保留舊資料"
                        errors += "ROUTE_STOPS: $msg"
                        saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, msg)
                    } else {
                        routeStopCount = stopsOutcome.data.routeStops.size
                        saveSuccess(
                            dataset = TransitDatasets.ROUTE_STOPS,
                            syncStartAt = syncStartAt,
                            remoteTimestamp = stopsOutcome.remoteTimestamp,
                            etag = stopsOutcome.etag,
                            rowCount = routeStopCount
                        )
                    }
                }
                is FetchOutcome.NotModified -> {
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
                is FetchOutcome.Failed -> {
                    errors += "STOPS: ${stopsOutcome.message}"
                    errors += "ROUTE_STOPS: ${stopsOutcome.message}"
                    if (stopsOutcome.retryable) {
                        retryableFailedDatasets += TransitDatasets.STOPS
                        retryableFailedDatasets += TransitDatasets.ROUTE_STOPS
                    }
                    saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, stopsOutcome.message)
                    saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, stopsOutcome.message)
                }
                null -> Unit
            }
        }

        val summary = "MTRB: routes=$routeCount, stops=$stopCount, routeStops=$routeStopCount"
        return if (errors.isEmpty()) {
            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = true,
                summary = summary,
                recoveredByRetry = isFinalRetry
            )
        } else {
            val retryPlan = if (!isFinalRetry && retryableFailedDatasets.isNotEmpty()) {
                PendingRetryPlan.Mtrb(
                    syncStartAt = syncStartAt,
                    failedDatasets = retryableFailedDatasets,
                    prevRoutesState = prevRoutesState,
                    prevStopsState = prevStopsState,
                    prevRouteStopsState = prevRouteStopsState
                )
            } else null

            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = summary,
                errorMessage = errors.joinToString("; "),
                retryPlan = retryPlan,
                hasRetryableFailures = retryableFailedDatasets.isNotEmpty()
            )
        }
    }

    private suspend fun <T> fetchCsv(
        label: String,
        ifNoneMatch: String?,
        allowNotModified: Boolean,
        maxAttempts: Int,
        onProgress: (String) -> Unit,
        call: suspend (String?) -> Response<ResponseBody>,
        parse: (rawCsv: String, lastModified: String?) -> T
    ): FetchOutcome<T> {
        return try {
            val response = rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = 1,
                maxAttempts = maxAttempts,
                baseDelayMs = MTRB_BASE_RETRY_DELAY_MS,
                maxDelayMs = MTRB_MAX_RETRY_DELAY_MS,
                jitterMaxMs = MTRB_RETRY_JITTER_MS,
                onRetry = { attempt, statusCode, waitMs ->
                    val seconds = waitMs / 1000L
                    val tag = if (statusCode > 0) "$statusCode" else "重試"
                    onProgress("$label $tag ${seconds}s $attempt/${(maxAttempts - 1).coerceAtLeast(1)}")
                }
            ) {
                call(ifNoneMatch)
            }

            when {
                response.code() == 304 && allowNotModified -> {
                    response.body()?.close()
                    FetchOutcome.NotModified
                }
                response.isSuccessful -> {
                    val rawCsv = response.body()?.use { it.string() }
                        ?: return FetchOutcome.Failed("回應內容為空", retryable = true)
                    if (rawCsv.isBlank()) {
                        return FetchOutcome.Failed("CSV 內容為空", retryable = true)
                    }
                    val lastModified = response.headers()["Last-Modified"]?.trim()?.ifBlank { null }
                    val etag = response.headers()["ETag"]?.trim()?.ifBlank { null }
                    val parsed = parse(rawCsv, lastModified)
                    FetchOutcome.Loaded(data = parsed, remoteTimestamp = lastModified, etag = etag)
                }
                else -> {
                    response.errorBody()?.close()
                    val code = response.code()
                    val msg = "HTTP $code ${response.message()}".trim()
                    FetchOutcome.Failed(
                        message = msg,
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
        const val OPERATOR_CODE = "MTRB"
        private const val MODE_BUS = "BUS"
        private const val HOST = "opendata.mtr.com.hk"
        private const val MIN_KEEP_RATIO = 0.5
        private const val CHUNK_SIZE = 500
        private const val MTRB_MAX_ATTEMPTS = 3
        private const val MTRB_FINAL_RETRY_ATTEMPTS = 2
        private const val MTRB_BASE_RETRY_DELAY_MS = 2_000L
        private const val MTRB_MAX_RETRY_DELAY_MS = 10_000L
        private const val MTRB_RETRY_JITTER_MS = 500L

        private val CIRCULAR_TC_SUFFIX = Regex("\\s*[\\(（]循環[線綫][\\)）]$")
        private val CIRCULAR_EN_SUFFIX = Regex("\\s*\\(circular\\)$", RegexOption.IGNORE_CASE)

        private val REQUIRED_ROUTE_HEADERS = listOf(
            "ROUTE_ID",
            "ROUTE_NAME_CHI",
            "ROUTE_NAME_ENG",
            "IS_CIRCULAR",
            "LINE_UP",
            "LINE_DOWN",
            "REFERENCE_ID"
        )

        private val REQUIRED_STOP_HEADERS = listOf(
            "ROUTE_ID",
            "DIRECTION",
            "STATION_SEQNO",
            "STATION_ID",
            "STATION_LATITUDE",
            "STATION_LONGITUDE",
            "STATION_NAME_CHI",
            "STATION_NAME_ENG",
            "REFERENCE_ID"
        )

        private fun buildHeaderIndex(
            headerRow: List<String>,
            requiredHeaders: List<String>,
            datasetName: String
        ): Map<String, Int> {
            val indexMap = headerRow.mapIndexed { index, name ->
                name.trim().uppercase() to index
            }.toMap()
            val missing = requiredHeaders.filterNot { it in indexMap }
            if (missing.isNotEmpty()) {
                throw IllegalArgumentException("$datasetName 缺少欄位: ${missing.joinToString(", ")}")
            }
            return indexMap
        }

        private fun List<String>.col(indexMap: Map<String, Int>, name: String): String {
            val idx = indexMap[name] ?: return ""
            return getOrNull(idx)?.trim().orEmpty()
        }

        private fun splitOriginDest(
            fullName: String,
            separator: String,
            circularSuffix: Regex
        ): Pair<String, String> {
            val cleaned = fullName.trim()
            val idx = cleaned.indexOf(separator, ignoreCase = true)
            if (idx < 0) {
                val stripped = cleaned.replace(circularSuffix, "").trim()
                return stripped to stripped
            }
            val orig = cleaned.substring(0, idx).trim()
            val dest = cleaned.substring(idx + separator.length)
                .replace(circularSuffix, "")
                .trim()
            return orig to dest
        }

        internal fun parseRoutesCsv(
            rawCsv: String,
            syncStartAt: Long,
            sourceTimestamp: String? = null
        ): List<TransitRouteEntity> {
            val rows = CsvParser.parse(rawCsv)
            if (rows.size < 2) {
                throw IllegalArgumentException("mtr_bus_routes.csv 無路線資料")
            }
            val idx = buildHeaderIndex(rows.first(), REQUIRED_ROUTE_HEADERS, "mtr_bus_routes.csv")
            val entities = mutableListOf<TransitRouteEntity>()

            for (row in rows.drop(1)) {
                val routeNo = row.col(idx, "ROUTE_ID")
                if (routeNo.isEmpty()) continue

                val referenceId = row.col(idx, "REFERENCE_ID").ifBlank { routeNo }
                val nameChi = row.col(idx, "ROUTE_NAME_CHI")
                val nameEng = row.col(idx, "ROUTE_NAME_ENG")
                val isCircular = row.col(idx, "IS_CIRCULAR") == "1"
                val lineUp = row.col(idx, "LINE_UP").ifBlank { null }
                val lineDown = row.col(idx, "LINE_DOWN").ifBlank { null }
                val isSpecial = referenceId != routeNo
                val isOvernight = routeNo.startsWith("N", ignoreCase = true)
                val searchKey = TransitKeyUtils.buildSearchKey(routeNo)
                val sortKey = TransitKeyUtils.buildSortKey(routeNo)

                val (origTc, destTc) = splitOriginDest(nameChi, "至", CIRCULAR_TC_SUFFIX)
                val (origEn, destEn) = splitOriginDest(nameEng, " to ", CIRCULAR_EN_SUFFIX)

                // Emit outbound/circular direction whenever LINE_UP is present (or fallback if both blank).
                if (lineUp != null || lineDown == null) {
                    entities += TransitRouteEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = routeNo,
                        bound = "O",
                        serviceType = referenceId,
                        mode = MODE_BUS,
                        region = null,
                        apiRouteId = routeNo,
                        apiBound = "UP",
                        lineRef = lineUp,
                        origTc = origTc,
                        origEn = origEn,
                        destTc = destTc,
                        destEn = destEn,
                        descTc = nameChi.ifBlank { null },
                        descEn = nameEng.ifBlank { null },
                        remarksTc = null,
                        remarksEn = null,
                        isCircular = isCircular,
                        isOvernight = isOvernight,
                        isSpecial = isSpecial,
                        searchKey = searchKey,
                        sortKey = sortKey,
                        sourceTimestamp = sourceTimestamp,
                        syncedAt = syncStartAt
                    )
                }

                // Emit inbound direction for non-circular two-way routes with LINE_DOWN.
                if (lineDown != null && !isCircular) {
                    entities += TransitRouteEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = routeNo,
                        bound = "I",
                        serviceType = referenceId,
                        mode = MODE_BUS,
                        region = null,
                        apiRouteId = routeNo,
                        apiBound = "DOWN",
                        lineRef = lineDown,
                        origTc = destTc,
                        origEn = destEn,
                        destTc = origTc,
                        destEn = origEn,
                        descTc = nameChi.ifBlank { null },
                        descEn = nameEng.ifBlank { null },
                        remarksTc = null,
                        remarksEn = null,
                        isCircular = false,
                        isOvernight = isOvernight,
                        isSpecial = isSpecial,
                        searchKey = searchKey,
                        sortKey = sortKey,
                        sourceTimestamp = sourceTimestamp,
                        syncedAt = syncStartAt
                    )
                }
            }

            val deduped = entities.distinctBy { it.routeKey }
            if (deduped.isEmpty()) {
                throw IllegalArgumentException("mtr_bus_routes.csv 解析後無有效路線")
            }
            return deduped
        }

        private data class RawStopRow(
            val routeNo: String,
            val bound: String,
            val seq: Int,
            val stopId: String,
            val lat: Double?,
            val lng: Double?,
            val nameTc: String,
            val nameEn: String,
            val referenceId: String
        ) {
            val isMainRoute: Boolean get() = referenceId == routeNo
        }

        internal fun parseStopsCsv(
            rawCsv: String,
            syncStartAt: Long,
            sourceTimestamp: String? = null
        ): ParsedMtrbStops {
            val rows = CsvParser.parse(rawCsv)
            if (rows.size < 2) {
                throw IllegalArgumentException("mtr_bus_stops.csv 無車站資料")
            }
            val idx = buildHeaderIndex(rows.first(), REQUIRED_STOP_HEADERS, "mtr_bus_stops.csv")
            val rawRows = mutableListOf<RawStopRow>()

            for (row in rows.drop(1)) {
                val routeNo = row.col(idx, "ROUTE_ID")
                val bound = row.col(idx, "DIRECTION").uppercase()
                val seq = row.col(idx, "STATION_SEQNO").toIntOrNull()
                val stopId = row.col(idx, "STATION_ID")
                if (routeNo.isEmpty() || bound.isEmpty() || seq == null || stopId.isEmpty()) continue

                val referenceId = row.col(idx, "REFERENCE_ID").ifBlank { routeNo }
                val lat = row.col(idx, "STATION_LATITUDE").toDoubleOrNull()
                val lng = row.col(idx, "STATION_LONGITUDE").toDoubleOrNull()
                val nameTc = row.col(idx, "STATION_NAME_CHI")
                val nameEn = row.col(idx, "STATION_NAME_ENG")

                rawRows += RawStopRow(
                    routeNo = routeNo,
                    bound = bound,
                    seq = seq,
                    stopId = stopId,
                    lat = lat,
                    lng = lng,
                    nameTc = nameTc,
                    nameEn = nameEn,
                    referenceId = referenceId
                )
            }

            if (rawRows.isEmpty()) {
                throw IllegalArgumentException("mtr_bus_stops.csv 解析後無有效車站")
            }

            // Pick canonical stop metadata per stop_id, preferring main routes (REFERENCE_ID == ROUTE_ID)
            // because they carry the fuller interchange labels (e.g. "港鐵兆康站 (南) (輕鐵兆康站)").
            val canonicalByStopId = LinkedHashMap<String, RawStopRow>()
            for (raw in rawRows) {
                val existing = canonicalByStopId[raw.stopId]
                if (existing == null || (!existing.isMainRoute && raw.isMainRoute)) {
                    canonicalByStopId[raw.stopId] = raw
                }
            }

            val stops = canonicalByStopId.values.map { canonical ->
                TransitStopEntity(
                    operatorCode = OPERATOR_CODE,
                    stopId = canonical.stopId,
                    stopCode = null,
                    mode = MODE_BUS,
                    nameTc = canonical.nameTc,
                    nameEn = canonical.nameEn,
                    locationTc = null,
                    locationEn = null,
                    lat = canonical.lat,
                    lng = canonical.lng,
                    enabled = true,
                    remarksTc = null,
                    remarksEn = null,
                    sourceTimestamp = sourceTimestamp,
                    syncedAt = syncStartAt
                )
            }

            val routeStops = rawRows.map { raw ->
                val canonical = canonicalByStopId.getValue(raw.stopId)
                TransitRouteStopEntity(
                    operatorCode = OPERATOR_CODE,
                    routeNo = raw.routeNo,
                    bound = raw.bound,
                    serviceType = raw.referenceId,
                    seq = raw.seq,
                    stopId = raw.stopId,
                    stopNameOverrideTc = raw.nameTc.takeIf { it != canonical.nameTc },
                    stopNameOverrideEn = raw.nameEn.takeIf { it != canonical.nameEn },
                    fareWeekday = null,
                    fareHoliday = null,
                    observeOnly = false,
                    sourceTimestamp = sourceTimestamp,
                    syncedAt = syncStartAt
                )
            }.distinctBy { "${it.routeNo}|${it.bound}|${it.serviceType}|${it.seq}" }

            return ParsedMtrbStops(stops = stops, routeStops = routeStops)
        }
    }
}
