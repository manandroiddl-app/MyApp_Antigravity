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
 * Sync fetcher for MTR Heavy Rail (`MTR`) using the official static monthly CSV dataset:
 * - `https://opendata.mtr.com.hk/data/mtr_lines_and_stations.csv`
 *
 * Key schema notes:
 * - Blank/trailing rows in the CSV are skipped via [CsvParser].
 * - Branch directions are split into `bound` (`DT`/`UT`) + `service_type`:
 *   - `DT` / `UT` -> `service_type = "MAIN"`
 *   - `LMC-DT` / `LMC-UT` -> `service_type = "LMC"`
 *   - `TKS-DT` / `TKS-UT` -> `service_type = "TKS"`
 * - `api_bound` maps `DT` -> `"DOWN"` and `UT` -> `"UP"` to match Next Train API keys.
 * - `stop_id` preserves each CSV `Station ID` (keeping `HOK`/`KOW`/`TSY` distinct per line),
 *   while `stop_code` stores the 3-letter `Station Code` required by Next Train API (`sta=TKO`).
 * - Downloads the CSV first and conditionally supplements Racecourse (`RAC`, `Station ID = 70`)
 *   and the `EAL` `RAC` branch (`service_type = "RAC"`, replacing `FOT`) only if `RAC` is absent.
 */
@Singleton
class MtrSyncFetcher @Inject constructor(
    private val apiService: MtrOpenDataApiService,
    private val database: AppDatabase,
    private val routeDao: TransitRouteDao,
    private val stopDao: TransitStopDao,
    private val routeStopDao: TransitRouteStopDao,
    private val syncStateDao: TransitSyncStateDao,
    private val rateLimitedExecutor: RateLimitedExecutor
) : OperatorSyncFetcher {

    override val operatorCode: String = OPERATOR_CODE

    internal data class ParsedMtrData(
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
            maxAttempts = MTR_MAX_ATTEMPTS,
            isFinalRetry = false,
            onProgress = onProgress
        )
    }

    override suspend fun retryPending(
        plan: PendingRetryPlan,
        mode: SyncMode,
        onProgress: (String) -> Unit
    ): OperatorSyncResult? {
        if (plan !is PendingRetryPlan.Mtr) return null
        return syncCsv(
            mode = mode,
            syncStartAt = plan.syncStartAt,
            prevRoutesState = plan.prevRoutesState,
            prevStopsState = plan.prevStopsState,
            prevRouteStopsState = plan.prevRouteStopsState,
            maxAttempts = MTR_FINAL_RETRY_ATTEMPTS,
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

        val prefix = if (isFinalRetry) "重試MTR" else "MTR"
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
                baseDelayMs = MTR_BASE_RETRY_DELAY_MS,
                maxDelayMs = MTR_MAX_RETRY_DELAY_MS,
                jitterMaxMs = MTR_RETRY_JITTER_MS,
                onRetry = { attempt, statusCode, waitMs ->
                    val seconds = waitMs / 1000L
                    val tag = if (statusCode > 0) "$statusCode" else "重試"
                    onProgress("$prefix $tag ${seconds}s $attempt/${(maxAttempts - 1).coerceAtLeast(1)}")
                }
            ) {
                apiService.getMtrLinesAndStations(ifNoneMatch)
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

        val summary = "MTR: routes=$routeCount, stops=$stopCount, routeStops=$routeStopCount"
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
            PendingRetryPlan.Mtr(
                syncStartAt = syncStartAt,
                prevRoutesState = prevRoutesState,
                prevStopsState = prevStopsState,
                prevRouteStopsState = prevRouteStopsState
            )
        } else null
        return OperatorSyncResult(
            operatorCode = operatorCode,
            succeeded = false,
            summary = "MTR: failed",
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
        const val OPERATOR_CODE = "MTR"
        private const val MODE_RAIL = "RAIL"
        private const val HOST = "opendata.mtr.com.hk"
        private const val MIN_KEEP_RATIO = 0.5
        private const val CHUNK_SIZE = 500
        private const val MTR_MAX_ATTEMPTS = 3
        private const val MTR_FINAL_RETRY_ATTEMPTS = 2
        private const val MTR_BASE_RETRY_DELAY_MS = 2_000L
        private const val MTR_MAX_RETRY_DELAY_MS = 10_000L
        private const val MTR_RETRY_JITTER_MS = 500L

        private const val SERVICE_TYPE_MAIN = "MAIN"
        private const val SERVICE_TYPE_LMC = "LMC"
        private const val SERVICE_TYPE_TKS = "TKS"
        private const val SERVICE_TYPE_RAC = "RAC"

        internal const val RAC_STOP_ID = "70"
        internal const val RAC_STOP_CODE = "RAC"
        internal const val RAC_NAME_TC = "馬場"
        internal const val RAC_NAME_EN = "Racecourse"
        private const val RAC_REMARKS_TC = "只在賽馬日及特別活動日開放"
        private const val RAC_REMARKS_EN = "Open on race days and special event days only"
        private const val RAC_ROUTE_REMARKS_TC = "只在賽馬日及特別活動日行駛"
        private const val RAC_ROUTE_REMARKS_EN = "Operates on race days and special event days only"

        private val LINE_NAMES = mapOf(
            "AEL" to ("機場快綫" to "Airport Express"),
            "DRL" to ("迪士尼綫" to "Disneyland Resort Line"),
            "EAL" to ("東鐵綫" to "East Rail Line"),
            "ISL" to ("港島綫" to "Island Line"),
            "KTL" to ("觀塘綫" to "Kwun Tong Line"),
            "SIL" to ("南港島綫" to "South Island Line"),
            "TCL" to ("東涌綫" to "Tung Chung Line"),
            "TKL" to ("將軍澳綫" to "Tseung Kwan O Line"),
            "TML" to ("屯馬綫" to "Tuen Ma Line"),
            "TWL" to ("荃灣綫" to "Tsuen Wan Line")
        )

        private val REQUIRED_HEADERS = listOf(
            "Line Code",
            "Direction",
            "Station Code",
            "Station ID",
            "Chinese Name",
            "English Name",
            "Sequence"
        )

        private data class ParsedDirection(
            val serviceType: String,
            val bound: String,
            val apiBound: String
        )

        private data class RawStationRow(
            val lineCode: String,
            val serviceType: String,
            val bound: String,
            val apiBound: String,
            val stationCode: String,
            val stationId: String,
            val nameTc: String,
            val nameEn: String,
            val seq: Int,
            val remarksTc: String? = null,
            val remarksEn: String? = null
        )

        private fun buildHeaderIndex(headerRow: List<String>): Map<String, Int> {
            val indexMap = headerRow.mapIndexed { index, name ->
                name.trim().uppercase() to index
            }.toMap()
            val missing = REQUIRED_HEADERS.filterNot { it.uppercase() in indexMap }
            if (missing.isNotEmpty()) {
                throw IllegalArgumentException("mtr_lines_and_stations.csv 缺少欄位: ${missing.joinToString(", ")}")
            }
            return indexMap
        }

        private fun List<String>.col(indexMap: Map<String, Int>, name: String): String {
            val idx = indexMap[name.uppercase()] ?: return ""
            return getOrNull(idx)?.trim().orEmpty()
        }

        private fun parseDirection(rawDirection: String): ParsedDirection {
            val upper = rawDirection.trim().uppercase()
            val dashIndex = upper.lastIndexOf('-')
            val serviceType = if (dashIndex > 0) upper.substring(0, dashIndex) else SERVICE_TYPE_MAIN
            val bound = if (dashIndex > 0 && dashIndex < upper.lastIndex) {
                upper.substring(dashIndex + 1)
            } else {
                upper
            }
            val apiBound = when (bound) {
                "UT" -> "UP"
                "DT" -> "DOWN"
                else -> bound
            }
            return ParsedDirection(
                serviceType = serviceType,
                bound = bound,
                apiBound = apiBound
            )
        }

        private fun buildLineDescription(lineCode: String, serviceType: String): Pair<String, String> {
            val (baseTc, baseEn) = LINE_NAMES[lineCode] ?: (lineCode to lineCode)
            return when {
                lineCode == "EAL" && serviceType == SERVICE_TYPE_LMC ->
                    "$baseTc (落馬洲支綫)" to "$baseEn (Lok Ma Chau Branch)"
                lineCode == "EAL" && serviceType == SERVICE_TYPE_RAC ->
                    "$baseTc (經馬場)" to "$baseEn (via Racecourse)"
                lineCode == "TKL" && serviceType == SERVICE_TYPE_TKS ->
                    "$baseTc (康城支綫)" to "$baseEn (LOHAS Park Branch)"
                serviceType != SERVICE_TYPE_MAIN ->
                    "$baseTc ($serviceType)" to "$baseEn ($serviceType)"
                else -> baseTc to baseEn
            }
        }

        internal fun parseCsv(
            rawCsv: String,
            syncStartAt: Long,
            sourceTimestamp: String? = null
        ): ParsedMtrData {
            val rows = CsvParser.parse(rawCsv)
            if (rows.size < 2) {
                throw IllegalArgumentException("mtr_lines_and_stations.csv 無路線及車站資料")
            }
            val idx = buildHeaderIndex(rows.first())
            val rawRows = mutableListOf<RawStationRow>()

            for (row in rows.drop(1)) {
                val lineCode = row.col(idx, "Line Code").uppercase()
                val rawDirection = row.col(idx, "Direction")
                val stationCode = row.col(idx, "Station Code").uppercase()
                val stationId = row.col(idx, "Station ID")
                val seq = row.col(idx, "Sequence").toDoubleOrNull()?.toInt()
                if (lineCode.isEmpty() || rawDirection.isEmpty() || stationCode.isEmpty() ||
                    stationId.isEmpty() || seq == null
                ) {
                    continue
                }

                val dir = parseDirection(rawDirection)
                rawRows += RawStationRow(
                    lineCode = lineCode,
                    serviceType = dir.serviceType,
                    bound = dir.bound,
                    apiBound = dir.apiBound,
                    stationCode = stationCode,
                    stationId = stationId,
                    nameTc = row.col(idx, "Chinese Name"),
                    nameEn = row.col(idx, "English Name"),
                    seq = seq
                )
            }

            if (rawRows.isEmpty()) {
                throw IllegalArgumentException("mtr_lines_and_stations.csv 解析後無有效資料")
            }

            // Conditionally supplement Racecourse (RAC) only if missing from the downloaded CSV.
            val hasRac = rawRows.any { it.stationCode == RAC_STOP_CODE }
            if (!hasRac) {
                val ealMainRowsByBound = rawRows
                    .filter { it.lineCode == "EAL" && it.serviceType == SERVICE_TYPE_MAIN }
                    .groupBy { it.bound }

                if (ealMainRowsByBound.isNotEmpty()) {
                    for ((_, boundRows) in ealMainRowsByBound) {
                        for (row in boundRows) {
                            rawRows += if (row.stationCode == "FOT") {
                                row.copy(
                                    serviceType = SERVICE_TYPE_RAC,
                                    stationCode = RAC_STOP_CODE,
                                    stationId = RAC_STOP_ID,
                                    nameTc = RAC_NAME_TC,
                                    nameEn = RAC_NAME_EN,
                                    remarksTc = RAC_REMARKS_TC,
                                    remarksEn = RAC_REMARKS_EN
                                )
                            } else {
                                row.copy(serviceType = SERVICE_TYPE_RAC)
                            }
                        }
                    }
                }
            }

            val stopsById = LinkedHashMap<String, TransitStopEntity>()
            for (raw in rawRows) {
                if (raw.stationId !in stopsById) {
                    stopsById[raw.stationId] = TransitStopEntity(
                        operatorCode = OPERATOR_CODE,
                        stopId = raw.stationId,
                        stopCode = raw.stationCode,
                        mode = MODE_RAIL,
                        nameTc = raw.nameTc,
                        nameEn = raw.nameEn,
                        locationTc = null,
                        locationEn = null,
                        lat = null,
                        lng = null,
                        enabled = true,
                        remarksTc = raw.remarksTc,
                        remarksEn = raw.remarksEn,
                        sourceTimestamp = sourceTimestamp,
                        syncedAt = syncStartAt
                    )
                }
            }

            // Guarantee RAC stop exists even if the CSV omitted EAL main rows for any reason.
            if (!hasRac && RAC_STOP_ID !in stopsById) {
                stopsById[RAC_STOP_ID] = TransitStopEntity(
                    operatorCode = OPERATOR_CODE,
                    stopId = RAC_STOP_ID,
                    stopCode = RAC_STOP_CODE,
                    mode = MODE_RAIL,
                    nameTc = RAC_NAME_TC,
                    nameEn = RAC_NAME_EN,
                    locationTc = null,
                    locationEn = null,
                    lat = null,
                    lng = null,
                    enabled = true,
                    remarksTc = RAC_REMARKS_TC,
                    remarksEn = RAC_REMARKS_EN,
                    sourceTimestamp = sourceTimestamp,
                    syncedAt = syncStartAt
                )
            }

            val groupedByRoute = rawRows.groupBy {
                Triple(it.lineCode, it.bound, it.serviceType)
            }

            val routes = mutableListOf<TransitRouteEntity>()
            val routeStops = mutableListOf<TransitRouteStopEntity>()

            for ((key, groupRows) in groupedByRoute) {
                val (lineCode, bound, serviceType) = key
                val ordered = groupRows.sortedBy { it.seq }
                val first = ordered.first()
                val last = ordered.last()
                val (descTc, descEn) = buildLineDescription(lineCode, serviceType)
                val isSpecial = serviceType == SERVICE_TYPE_RAC

                routes += TransitRouteEntity(
                    operatorCode = OPERATOR_CODE,
                    routeNo = lineCode,
                    bound = bound,
                    serviceType = serviceType,
                    mode = MODE_RAIL,
                    region = null,
                    apiRouteId = lineCode,
                    apiBound = first.apiBound,
                    lineRef = null,
                    origTc = first.nameTc,
                    origEn = first.nameEn,
                    destTc = last.nameTc,
                    destEn = last.nameEn,
                    descTc = descTc,
                    descEn = descEn,
                    remarksTc = if (isSpecial) RAC_ROUTE_REMARKS_TC else null,
                    remarksEn = if (isSpecial) RAC_ROUTE_REMARKS_EN else null,
                    isCircular = false,
                    isOvernight = false,
                    isSpecial = isSpecial,
                    searchKey = TransitKeyUtils.buildSearchKey(lineCode),
                    sortKey = TransitKeyUtils.buildSortKey(lineCode),
                    sourceTimestamp = sourceTimestamp,
                    syncedAt = syncStartAt
                )

                for (row in ordered) {
                    routeStops += TransitRouteStopEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = lineCode,
                        bound = bound,
                        serviceType = serviceType,
                        seq = row.seq,
                        stopId = row.stationId,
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

            return ParsedMtrData(
                routes = dedupedRoutes,
                stops = stopsById.values.toList(),
                routeStops = dedupedRouteStops
            )
        }
    }
}
