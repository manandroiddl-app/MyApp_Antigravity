package com.example.lifeapp.feature.transit.data.sync.fetcher

import androidx.room.withTransaction
import com.example.lifeapp.data.local.AppDatabase
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitScheduleDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.example.lifeapp.feature.transit.data.local.entity.TransitFareEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitHeadwayTimetableEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitSyncStateEntity
import com.example.lifeapp.feature.transit.data.remote.hkkf.HkkfApiService
import com.example.lifeapp.feature.transit.data.remote.hkkf.HkkfPierDto
import com.example.lifeapp.feature.transit.data.remote.hkkf.HkkfRouteDto
import com.example.lifeapp.feature.transit.data.sync.OperatorSyncResult
import com.example.lifeapp.feature.transit.data.sync.PendingRetryPlan
import com.example.lifeapp.feature.transit.data.sync.SyncMode
import com.example.lifeapp.feature.transit.data.sync.TransitDatasets
import com.example.lifeapp.feature.transit.data.sync.TransitRetryPolicy
import com.example.lifeapp.feature.transit.data.sync.TransitSyncStatus
import com.example.lifeapp.feature.transit.data.sync.util.CsvParser
import com.example.lifeapp.feature.transit.data.sync.util.RateLimitedExecutor
import com.example.lifeapp.feature.transit.data.sync.util.TransitKeyUtils
import com.example.lifeapp.feature.transit.data.sync.util.asDoubleOrNullLenient
import com.example.lifeapp.feature.transit.data.sync.util.asIdStringOrNullLenient
import com.example.lifeapp.feature.transit.data.sync.util.trimmedOrEmpty
import com.example.lifeapp.feature.transit.data.sync.util.trimmedOrNull
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sync fetcher for Hong Kong & Kowloon Ferry (`HKKF`).
 *
 * Endpoints under `https://www.hkkfeta.com/`:
 * - `opendata/route` (JSON)
 * - `opendata/pier/{pier_id}` (JSON, valid IDs 1..6)
 * - `opendata/time_table/{route_id}/{direction}` (CSV, `outbound` / `inbound`)
 * - `opendata/fare_table/{route_id}` (CSV)
 *
 * Key data quirks handled:
 * - Route origin/destination always come from `origin_*` / `destination_*` (spec sample
 *   for `route_id=1` mismatched `route_name_en` vs `destination_en`).
 * - Timetable remarks contain broken HTML fragments (`rgb(...);">@ ...</span>`) and `&nbsp;`.
 * - Timetable sailing lists are Python-style single-quoted arrays with marker prefixes
 *   (`@`, `^`, `#`, `*`, `{ }`, `🞁` corresponding to `▲`).
 * - Fare CSV rows may omit Sunday price (`month_ticket/月票,893`), use `--` for N/A, or
 *   use `Free 免費` for children under 3.
 */
@Singleton
class HkkfSyncFetcher @Inject constructor(
    private val apiService: HkkfApiService,
    private val database: AppDatabase,
    private val routeDao: TransitRouteDao,
    private val stopDao: TransitStopDao,
    private val routeStopDao: TransitRouteStopDao,
    private val scheduleDao: TransitScheduleDao,
    private val syncStateDao: TransitSyncStateDao,
    private val rateLimitedExecutor: RateLimitedExecutor
) : OperatorSyncFetcher {

    override val operatorCode: String = OPERATOR_CODE

    override suspend fun sync(
        mode: SyncMode,
        syncStartAt: Long,
        onProgress: (String) -> Unit
    ): OperatorSyncResult {
        val prevRoutesState = syncStateDao.get(operatorCode, TransitDatasets.ROUTES)
        val prevStopsState = syncStateDao.get(operatorCode, TransitDatasets.STOPS)
        val prevRouteStopsState = syncStateDao.get(operatorCode, TransitDatasets.ROUTE_STOPS)
        val prevTimetablesState = syncStateDao.get(operatorCode, TransitDatasets.TIMETABLES)
        val prevFaresState = syncStateDao.get(operatorCode, TransitDatasets.FARES)

        markSyncing(TransitDatasets.ROUTES, prevRoutesState, syncStartAt)
        markSyncing(TransitDatasets.STOPS, prevStopsState, syncStartAt)
        markSyncing(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt)
        markSyncing(TransitDatasets.TIMETABLES, prevTimetablesState, syncStartAt)
        markSyncing(TransitDatasets.FARES, prevFaresState, syncStartAt)

        // Step 1: Fetch route list.
        onProgress("HKKF 路線")
        val routeResponse = try {
            rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = MAX_CONCURRENCY,
                maxAttempts = MAX_ATTEMPTS,
                baseDelayMs = BASE_RETRY_DELAY_MS,
                maxDelayMs = MAX_RETRY_DELAY_MS
            ) {
                apiService.getRoutes(
                    ifNoneMatch = if (mode == SyncMode.ONGOING_SYNC) prevRoutesState?.etag else null
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            return failAll(
                syncStartAt = syncStartAt,
                prevRoutesState = prevRoutesState,
                prevStopsState = prevStopsState,
                prevRouteStopsState = prevRouteStopsState,
                prevTimetablesState = prevTimetablesState,
                prevFaresState = prevFaresState,
                error = "ROUTES: $msg",
                retryable = true,
                isFinalRetry = false
            )
        }

        val routes: List<TransitRouteEntity>
        val routeStops: List<TransitRouteStopEntity>
        val routeIds: List<String>
        val routesRemoteTs: String?
        val routesEtag: String?
        val routesLoaded: Boolean

        when {
            routeResponse.code() == 304 && mode == SyncMode.ONGOING_SYNC -> {
                routes = emptyList()
                routeStops = emptyList()
                routeIds = KNOWN_ROUTE_IDS
                routesRemoteTs = prevRoutesState?.remoteTimestamp
                routesEtag = prevRoutesState?.etag
                routesLoaded = false
            }
            routeResponse.isSuccessful -> {
                val body = routeResponse.body()
                val rawRoutes = body?.data.orEmpty()
                if (rawRoutes.isEmpty()) {
                    return failAll(
                        syncStartAt = syncStartAt,
                        prevRoutesState = prevRoutesState,
                        prevStopsState = prevStopsState,
                        prevRouteStopsState = prevRouteStopsState,
                        prevTimetablesState = prevTimetablesState,
                        prevFaresState = prevFaresState,
                        error = "ROUTES: 回應資料為空",
                        retryable = true,
                        isFinalRetry = false
                    )
                }
                routesRemoteTs = body?.generatedTimestamp.trimmedOrNull()
                routesEtag = routeResponse.headers()["ETag"].trimmedOrNull()
                val parsedRoutes = parseRoutes(rawRoutes, syncStartAt, routesRemoteTs)
                routes = parsedRoutes.routes
                routeStops = parsedRoutes.routeStops
                routeIds = parsedRoutes.routeIds
                routesLoaded = true
            }
            else -> {
                val code = routeResponse.code()
                return failAll(
                    syncStartAt = syncStartAt,
                    prevRoutesState = prevRoutesState,
                    prevStopsState = prevStopsState,
                    prevRouteStopsState = prevRouteStopsState,
                    prevTimetablesState = prevTimetablesState,
                    prevFaresState = prevFaresState,
                    error = "ROUTES: HTTP $code ${routeResponse.message()}".trim(),
                    retryable = TransitRetryPolicy.isRetryableHttpCode(code),
                    isFinalRetry = false
                )
            }
        }

        // Step 2: Fetch piers 1..6.
        val pierIds = KNOWN_PIER_IDS
        val timetableKeys = routeIds.flatMap { routeId ->
            DIRECTIONS.map { dir -> "$routeId|$dir" }
        }

        return fetchDetailsAndCommit(
            syncStartAt = syncStartAt,
            isFinalRetry = false,
            routesToReplace = if (routesLoaded) routes else null,
            routeStopsToReplace = if (routesLoaded) routeStops else null,
            routesRemoteTs = routesRemoteTs,
            routesEtag = routesEtag,
            routesNotModified = !routesLoaded,
            allRouteIds = routeIds,
            pierIdsToFetch = pierIds,
            timetableKeysToFetch = timetableKeys,
            fareRouteIdsToFetch = routeIds,
            existingNonRetryableErrors = emptyMap(),
            prevRoutesState = prevRoutesState,
            prevStopsState = prevStopsState,
            prevRouteStopsState = prevRouteStopsState,
            prevTimetablesState = prevTimetablesState,
            prevFaresState = prevFaresState,
            onProgress = onProgress
        )
    }

    override suspend fun retryPending(
        plan: PendingRetryPlan,
        mode: SyncMode,
        onProgress: (String) -> Unit
    ): OperatorSyncResult? {
        if (plan !is PendingRetryPlan.Hkkf) return null
        if (plan.fullRetry) {
            return sync(mode, plan.syncStartAt, onProgress).copy(
                recoveredByRetry = false
            ).let { res ->
                res.copy(
                    recoveredByRetry = res.succeeded,
                    retryPlan = null,
                    hasRetryableFailures = false
                )
            }
        }

        return fetchDetailsAndCommit(
            syncStartAt = plan.syncStartAt,
            isFinalRetry = true,
            routesToReplace = null,
            routeStopsToReplace = null,
            routesRemoteTs = plan.prevRoutesState?.remoteTimestamp,
            routesEtag = plan.prevRoutesState?.etag,
            routesNotModified = false,
            allRouteIds = plan.routeIds,
            pierIdsToFetch = plan.failedPierIds.toList().sorted(),
            timetableKeysToFetch = plan.failedTimetableKeys.toList().sorted(),
            fareRouteIdsToFetch = plan.failedFareRouteIds.toList().sorted(),
            existingNonRetryableErrors = plan.nonRetryableErrors,
            prevRoutesState = plan.prevRoutesState,
            prevStopsState = plan.prevStopsState,
            prevRouteStopsState = plan.prevRouteStopsState,
            prevTimetablesState = plan.prevTimetablesState,
            prevFaresState = plan.prevFaresState,
            onProgress = onProgress
        )
    }

    private suspend fun fetchDetailsAndCommit(
        syncStartAt: Long,
        isFinalRetry: Boolean,
        routesToReplace: List<TransitRouteEntity>?,
        routeStopsToReplace: List<TransitRouteStopEntity>?,
        routesRemoteTs: String?,
        routesEtag: String?,
        routesNotModified: Boolean,
        allRouteIds: List<String>,
        pierIdsToFetch: List<String>,
        timetableKeysToFetch: List<String>,
        fareRouteIdsToFetch: List<String>,
        existingNonRetryableErrors: Map<String, String>,
        prevRoutesState: TransitSyncStateEntity?,
        prevStopsState: TransitSyncStateEntity?,
        prevRouteStopsState: TransitSyncStateEntity?,
        prevTimetablesState: TransitSyncStateEntity?,
        prevFaresState: TransitSyncStateEntity?,
        onProgress: (String) -> Unit
    ): OperatorSyncResult {
        val prefix = if (isFinalRetry) "重試HKKF" else "HKKF"
        val maxAttempts = if (isFinalRetry) FINAL_RETRY_ATTEMPTS else MAX_ATTEMPTS

        val loadedStops = mutableListOf<TransitStopEntity>()
        val loadedTimetables = mutableListOf<TransitHeadwayTimetableEntity>()
        val loadedFares = mutableListOf<TransitFareEntity>()

        val failedPierIds = linkedSetOf<String>()
        val failedTimetableKeys = linkedSetOf<String>()
        val failedFareRouteIds = linkedSetOf<String>()
        val nonRetryableErrors = existingNonRetryableErrors.toMutableMap()
        val retryableErrorMessages = linkedMapOf<String, String>()

        var latestStopTs: String? = null
        var latestTimetableTs: String? = null
        var latestFareTs: String? = null

        // Fetch piers.
        for ((index, pierId) in pierIdsToFetch.withIndex()) {
            onProgress("$prefix 碼頭 ${index + 1}/${pierIdsToFetch.size}")
            try {
                val response = rateLimitedExecutor.execute(
                    host = HOST,
                    maxConcurrency = MAX_CONCURRENCY,
                    maxAttempts = maxAttempts,
                    baseDelayMs = BASE_RETRY_DELAY_MS,
                    maxDelayMs = MAX_RETRY_DELAY_MS
                ) {
                    apiService.getPier(pierId)
                }
                if (response.isSuccessful) {
                    val envelope = response.body()
                    val dto = envelope?.data
                    val ts = envelope?.generatedTimestamp.trimmedOrNull()
                    if (ts != null) latestStopTs = ts
                    val stop = dto?.let { mapPierDto(it, pierId, syncStartAt, ts) }
                    if (stop != null) {
                        loadedStops += stop
                    } else {
                        val msg = "pier $pierId 回應為空"
                        failedPierIds += pierId
                        retryableErrorMessages["pier:$pierId"] = msg
                    }
                } else {
                    val code = response.code()
                    val msg = "HTTP $code ${response.message()}".trim()
                    if (TransitRetryPolicy.isRetryableHttpCode(code)) {
                        failedPierIds += pierId
                        retryableErrorMessages["pier:$pierId"] = msg
                    } else {
                        nonRetryableErrors["pier:$pierId"] = msg
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                failedPierIds += pierId
                retryableErrorMessages["pier:$pierId"] = msg
            }
        }

        // Fetch timetables.
        for ((index, key) in timetableKeysToFetch.withIndex()) {
            val parts = key.split("|", limit = 2)
            val routeId = parts[0]
            val direction = parts.getOrNull(1) ?: continue
            onProgress("$prefix 班期 ${index + 1}/${timetableKeysToFetch.size}")
            try {
                val response = rateLimitedExecutor.execute(
                    host = HOST,
                    maxConcurrency = MAX_CONCURRENCY,
                    maxAttempts = maxAttempts,
                    baseDelayMs = BASE_RETRY_DELAY_MS,
                    maxDelayMs = MAX_RETRY_DELAY_MS
                ) {
                    apiService.getTimetable(routeId, direction)
                }
                if (response.isSuccessful) {
                    val rawCsv = response.body()?.use { it.string() }.orEmpty()
                    val lastModified = response.headers()["Last-Modified"].trimmedOrNull()
                    if (lastModified != null) latestTimetableTs = lastModified
                    if (rawCsv.isBlank()) {
                        failedTimetableKeys += key
                        retryableErrorMessages["tt:$key"] = "CSV 為空"
                    } else {
                        loadedTimetables += parseTimetableCsv(
                            rawCsv = rawCsv,
                            fallbackRouteId = routeId,
                            fallbackDirection = direction,
                            syncStartAt = syncStartAt
                        )
                    }
                } else {
                    response.errorBody()?.close()
                    val code = response.code()
                    val msg = "HTTP $code ${response.message()}".trim()
                    if (TransitRetryPolicy.isRetryableHttpCode(code)) {
                        failedTimetableKeys += key
                        retryableErrorMessages["tt:$key"] = msg
                    } else {
                        nonRetryableErrors["tt:$key"] = msg
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                nonRetryableErrors["tt:$key"] = e.localizedMessage?.takeIf { it.isNotBlank() } ?: "CSV 格式異常"
            } catch (e: Exception) {
                val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                failedTimetableKeys += key
                retryableErrorMessages["tt:$key"] = msg
            }
        }

        // Fetch fare tables.
        for ((index, routeId) in fareRouteIdsToFetch.withIndex()) {
            onProgress("$prefix 票價 ${index + 1}/${fareRouteIdsToFetch.size}")
            try {
                val response = rateLimitedExecutor.execute(
                    host = HOST,
                    maxConcurrency = MAX_CONCURRENCY,
                    maxAttempts = maxAttempts,
                    baseDelayMs = BASE_RETRY_DELAY_MS,
                    maxDelayMs = MAX_RETRY_DELAY_MS
                ) {
                    apiService.getFareTable(routeId)
                }
                if (response.isSuccessful) {
                    val rawCsv = response.body()?.use { it.string() }.orEmpty()
                    val lastModified = response.headers()["Last-Modified"].trimmedOrNull()
                    if (lastModified != null) latestFareTs = lastModified
                    if (rawCsv.isBlank()) {
                        failedFareRouteIds += routeId
                        retryableErrorMessages["fare:$routeId"] = "CSV 為空"
                    } else {
                        loadedFares += parseFareTableCsv(
                            rawCsv = rawCsv,
                            routeId = routeId,
                            syncStartAt = syncStartAt
                        )
                    }
                } else {
                    response.errorBody()?.close()
                    val code = response.code()
                    val msg = "HTTP $code ${response.message()}".trim()
                    if (TransitRetryPolicy.isRetryableHttpCode(code)) {
                        failedFareRouteIds += routeId
                        retryableErrorMessages["fare:$routeId"] = msg
                    } else {
                        nonRetryableErrors["fare:$routeId"] = msg
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                nonRetryableErrors["fare:$routeId"] = e.localizedMessage?.takeIf { it.isNotBlank() } ?: "CSV 格式異常"
            } catch (e: Exception) {
                val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                failedFareRouteIds += routeId
                retryableErrorMessages["fare:$routeId"] = msg
            }
        }

        // Atomic WAL commit inside a single transaction.
        onProgress("$prefix 寫入DB")
        var routeCount = prevRoutesState?.rowCount ?: 0
        var routeStopCount = prevRouteStopsState?.rowCount ?: 0
        var stopCount = prevStopsState?.rowCount ?: 0
        var timetableCount = prevTimetablesState?.rowCount ?: 0
        var fareCount = prevFaresState?.rowCount ?: 0
        val datasetErrors = mutableListOf<String>()

        val hasStopNonRetryable = nonRetryableErrors.keys.any { it.startsWith("pier:") }
        val hasTtNonRetryable = nonRetryableErrors.keys.any { it.startsWith("tt:") }
        val hasFareNonRetryable = nonRetryableErrors.keys.any { it.startsWith("fare:") }

        database.withTransaction {
            // ROUTES & ROUTE_STOPS (Pass 1 only)
            if (routesToReplace != null) {
                val stale = routeDao.replaceOperatorRoutes(
                    operatorCode = operatorCode,
                    routes = routesToReplace,
                    cutoffSyncedAt = syncStartAt,
                    minKeepRatio = MIN_KEEP_RATIO,
                    chunkSize = CHUNK_SIZE
                )
                if (stale == -1) {
                    val msg = "路線數量異常下降 (${routesToReplace.size} < 舊資料 50%)，已保留舊資料"
                    datasetErrors += "ROUTES: $msg"
                    saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg)
                } else {
                    routeCount = routesToReplace.size
                    saveSuccess(TransitDatasets.ROUTES, syncStartAt, routesRemoteTs, routesEtag, routeCount)
                }
            } else if (routesNotModified) {
                saveSuccess(TransitDatasets.ROUTES, syncStartAt, routesRemoteTs, routesEtag, routeCount)
            }

            if (routeStopsToReplace != null) {
                val stale = routeStopDao.replaceOperatorRouteStops(
                    operatorCode = operatorCode,
                    routeStops = routeStopsToReplace,
                    cutoffSyncedAt = syncStartAt,
                    minKeepRatio = MIN_KEEP_RATIO,
                    chunkSize = CHUNK_SIZE
                )
                if (stale == -1) {
                    val msg = "碼頭站序數量異常下降 (${routeStopsToReplace.size} < 舊資料 50%)，已保留舊資料"
                    datasetErrors += "ROUTE_STOPS: $msg"
                    saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, msg)
                } else {
                    routeStopCount = routeStopsToReplace.size
                    saveSuccess(TransitDatasets.ROUTE_STOPS, syncStartAt, routesRemoteTs, routesEtag, routeStopCount)
                }
            } else if (routesNotModified) {
                saveSuccess(TransitDatasets.ROUTE_STOPS, syncStartAt, routesRemoteTs, routesEtag, routeStopCount)
            }

            // STOPS
            if (pierIdsToFetch.isNotEmpty()) {
                val stopsComplete = failedPierIds.isEmpty() && !hasStopNonRetryable
                if (loadedStops.isNotEmpty()) {
                    if (stopsComplete && !isFinalRetry) {
                        val stale = stopDao.replaceOperatorStops(
                            operatorCode = operatorCode,
                            stops = loadedStops,
                            cutoffSyncedAt = syncStartAt,
                            hardDeleteStale = false,
                            minKeepRatio = MIN_KEEP_RATIO,
                            chunkSize = CHUNK_SIZE
                        )
                        if (stale == -1) {
                            val msg = "碼頭數量異常下降 (${loadedStops.size} < 舊資料 50%)，已保留舊資料"
                            datasetErrors += "STOPS: $msg"
                            saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, msg)
                        } else {
                            stopCount = loadedStops.size
                            saveSuccess(TransitDatasets.STOPS, syncStartAt, latestStopTs, null, stopCount)
                        }
                    } else {
                        loadedStops.chunked(CHUNK_SIZE).forEach { stopDao.upsertAll(it) }
                        if (stopsComplete) {
                            val totalStops = stopDao.countByOperator(operatorCode)
                            stopCount = totalStops
                            saveSuccess(TransitDatasets.STOPS, syncStartAt, latestStopTs, null, totalStops)
                        } else {
                            val msg = formatErrors(
                                retryableErrorMessages.filterKeys { it.startsWith("pier:") } +
                                    nonRetryableErrors.filterKeys { it.startsWith("pier:") }
                            )
                            datasetErrors += "STOPS: $msg"
                            saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, msg)
                        }
                    }
                } else {
                    val msg = formatErrors(
                        retryableErrorMessages.filterKeys { it.startsWith("pier:") } +
                            nonRetryableErrors.filterKeys { it.startsWith("pier:") }
                    ).ifBlank { "碼頭資料為空" }
                    datasetErrors += "STOPS: $msg"
                    saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, msg)
                }
            }

            // TIMETABLES
            if (timetableKeysToFetch.isNotEmpty()) {
                val ttComplete = failedTimetableKeys.isEmpty() && !hasTtNonRetryable
                val prevCount = scheduleDao.countHeadwaysByOperator(operatorCode)
                if (loadedTimetables.isNotEmpty()) {
                    loadedTimetables.chunked(CHUNK_SIZE).forEach { scheduleDao.upsertHeadways(it) }
                }
                if (ttComplete) {
                    val syncedCount = scheduleDao.countHeadwaysSyncedSince(operatorCode, syncStartAt)
                    val meetsThreshold = prevCount == 0 ||
                        (syncedCount > 0 && syncedCount >= (prevCount * MIN_KEEP_RATIO).toInt())
                    if (meetsThreshold) {
                        scheduleDao.deleteStaleHeadways(operatorCode, syncStartAt)
                        timetableCount = syncedCount
                        saveSuccess(TransitDatasets.TIMETABLES, syncStartAt, latestTimetableTs, null, timetableCount)
                    } else {
                        val msg = "班期數量異常下降 ($syncedCount < 舊資料 50%)，已保留舊資料"
                        datasetErrors += "TIMETABLES: $msg"
                        saveFailed(TransitDatasets.TIMETABLES, prevTimetablesState, syncStartAt, msg)
                    }
                } else {
                    val msg = formatErrors(
                        retryableErrorMessages.filterKeys { it.startsWith("tt:") } +
                            nonRetryableErrors.filterKeys { it.startsWith("tt:") }
                    ).ifBlank { "班期下載失敗" }
                    datasetErrors += "TIMETABLES: $msg"
                    saveFailed(TransitDatasets.TIMETABLES, prevTimetablesState, syncStartAt, msg)
                }
            }

            // FARES
            if (fareRouteIdsToFetch.isNotEmpty()) {
                val fareComplete = failedFareRouteIds.isEmpty() && !hasFareNonRetryable
                val prevCount = scheduleDao.countFaresByOperator(operatorCode)
                if (loadedFares.isNotEmpty()) {
                    loadedFares.chunked(CHUNK_SIZE).forEach { scheduleDao.upsertFares(it) }
                }
                if (fareComplete) {
                    val syncedCount = scheduleDao.countFaresSyncedSince(operatorCode, syncStartAt)
                    val meetsThreshold = prevCount == 0 ||
                        (syncedCount > 0 && syncedCount >= (prevCount * MIN_KEEP_RATIO).toInt())
                    if (meetsThreshold) {
                        scheduleDao.deleteStaleFares(operatorCode, syncStartAt)
                        fareCount = syncedCount
                        saveSuccess(TransitDatasets.FARES, syncStartAt, latestFareTs, null, fareCount)
                    } else {
                        val msg = "票價數量異常下降 ($syncedCount < 舊資料 50%)，已保留舊資料"
                        datasetErrors += "FARES: $msg"
                        saveFailed(TransitDatasets.FARES, prevFaresState, syncStartAt, msg)
                    }
                } else {
                    val msg = formatErrors(
                        retryableErrorMessages.filterKeys { it.startsWith("fare:") } +
                            nonRetryableErrors.filterKeys { it.startsWith("fare:") }
                    ).ifBlank { "票價下載失敗" }
                    datasetErrors += "FARES: $msg"
                    saveFailed(TransitDatasets.FARES, prevFaresState, syncStartAt, msg)
                }
            }
        }

        val hasRetryable = failedPierIds.isNotEmpty() ||
            failedTimetableKeys.isNotEmpty() ||
            failedFareRouteIds.isNotEmpty()

        val summary = "HKKF: routes=$routeCount, stops=$stopCount, routeStops=$routeStopCount, timetables=$timetableCount, fares=$fareCount"
        return if (datasetErrors.isEmpty()) {
            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = true,
                summary = summary,
                recoveredByRetry = isFinalRetry
            )
        } else {
            val retryPlan = if (!isFinalRetry && hasRetryable) {
                PendingRetryPlan.Hkkf(
                    syncStartAt = syncStartAt,
                    fullRetry = false,
                    routeIds = allRouteIds,
                    failedPierIds = failedPierIds,
                    failedTimetableKeys = failedTimetableKeys,
                    failedFareRouteIds = failedFareRouteIds,
                    nonRetryableErrors = nonRetryableErrors,
                    prevRoutesState = prevRoutesState,
                    prevStopsState = prevStopsState,
                    prevRouteStopsState = prevRouteStopsState,
                    prevTimetablesState = prevTimetablesState,
                    prevFaresState = prevFaresState
                )
            } else null

            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = summary,
                errorMessage = datasetErrors.joinToString("; "),
                retryPlan = retryPlan,
                hasRetryableFailures = hasRetryable
            )
        }
    }

    private suspend fun failAll(
        syncStartAt: Long,
        prevRoutesState: TransitSyncStateEntity?,
        prevStopsState: TransitSyncStateEntity?,
        prevRouteStopsState: TransitSyncStateEntity?,
        prevTimetablesState: TransitSyncStateEntity?,
        prevFaresState: TransitSyncStateEntity?,
        error: String,
        retryable: Boolean,
        isFinalRetry: Boolean
    ): OperatorSyncResult {
        database.withTransaction {
            saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, error)
            saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, error)
            saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, error)
            saveFailed(TransitDatasets.TIMETABLES, prevTimetablesState, syncStartAt, error)
            saveFailed(TransitDatasets.FARES, prevFaresState, syncStartAt, error)
        }
        val retryPlan = if (!isFinalRetry && retryable) {
            PendingRetryPlan.Hkkf(
                syncStartAt = syncStartAt,
                fullRetry = true,
                prevRoutesState = prevRoutesState,
                prevStopsState = prevStopsState,
                prevRouteStopsState = prevRouteStopsState,
                prevTimetablesState = prevTimetablesState,
                prevFaresState = prevFaresState
            )
        } else null
        return OperatorSyncResult(
            operatorCode = operatorCode,
            succeeded = false,
            summary = "HKKF: failed",
            errorMessage = error,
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

    private fun formatErrors(errors: Map<String, String>): String {
        if (errors.isEmpty()) return ""
        return errors.entries.sortedBy { it.key }.joinToString(", ") { (k, v) -> "$k($v)" }
    }

    companion object {
        const val OPERATOR_CODE = "HKKF"
        private const val MODE_FERRY = "FERRY"
        private const val SERVICE_TYPE_DEFAULT = "1"
        private const val HOST = "www.hkkfeta.com"
        private const val MAX_CONCURRENCY = 2
        private const val MAX_ATTEMPTS = 3
        private const val FINAL_RETRY_ATTEMPTS = 2
        private const val BASE_RETRY_DELAY_MS = 1_500L
        private const val MAX_RETRY_DELAY_MS = 10_000L
        private const val MIN_KEEP_RATIO = 0.5
        private const val CHUNK_SIZE = 500
        private const val MASK_MON_SAT = 0b0111111 // Mon..Sat
        private const val MASK_SUN = 0b1000000     // Sun

        private val KNOWN_PIER_IDS = listOf("1", "2", "3", "4", "5", "6")
        private val KNOWN_ROUTE_IDS = listOf("1", "2", "3", "4")
        private val DIRECTIONS = listOf("outbound", "inbound")

        // Verified against HKKF API Specification v1.2 p.4 & p.7.
        private val ROUTE_PIER_MAP: Map<String, Pair<String, String>> = mapOf(
            "1" to ("1" to "5"), // Central Pier 4 <-> Sok Kwu Wan
            "2" to ("1" to "3"), // Central Pier 4 <-> Yung Shue Wan
            "3" to ("2" to "4"), // Central Pier 6 <-> Peng Chau
            "4" to ("4" to "6")  // Peng Chau <-> Hei Ling Chau
        )

        private val SINGLE_QUOTED_ITEM_REGEX = Regex("'([^']*)'")
        private val TIME_REGEX = Regex("""(\d{1,2}):(\d{2})""")
        private val HTML_TAG_REGEX = Regex("""<[^>]*>""")
        private val LEADING_BROKEN_STYLE_REGEX = Regex("""^[^<]*">""")
        private val MULTI_SPACE_REGEX = Regex("""[ \t]+""")
        private val MARKER_SYMBOLS = listOf("^", "@", "#", "*", "▲", "{}")

        internal data class ParsedHkkfRoutes(
            val routes: List<TransitRouteEntity>,
            val routeStops: List<TransitRouteStopEntity>,
            val routeIds: List<String>
        )

        internal fun parseRoutes(
            rawRoutes: List<HkkfRouteDto>,
            syncStartAt: Long,
            sourceTimestamp: String?
        ): ParsedHkkfRoutes {
            val routes = mutableListOf<TransitRouteEntity>()
            val routeStops = mutableListOf<TransitRouteStopEntity>()
            val routeIds = mutableListOf<String>()

            for (dto in rawRoutes) {
                val routeId = dto.routeId.asIdStringOrNullLenient() ?: continue
                // Always derive origin/destination from origin_*/destination_* (spec quirk on route_id=1).
                val origTc = dto.originTc.trimmedOrEmpty()
                val origEn = dto.originEn.trimmedOrEmpty()
                val destTc = dto.destinationTc.trimmedOrEmpty()
                val destEn = dto.destinationEn.trimmedOrEmpty()
                val descTc = dto.routeNameTc.trimmedOrNull()
                val descEn = dto.routeNameEn.trimmedOrNull()
                val searchKey = TransitKeyUtils.buildSearchKey(routeId)
                val sortKey = TransitKeyUtils.buildSortKey(routeId)
                routeIds += routeId

                routes += TransitRouteEntity(
                    operatorCode = OPERATOR_CODE,
                    routeNo = routeId,
                    bound = "O",
                    serviceType = SERVICE_TYPE_DEFAULT,
                    mode = MODE_FERRY,
                    region = null,
                    apiRouteId = routeId,
                    apiBound = "outbound",
                    lineRef = null,
                    origTc = origTc,
                    origEn = origEn,
                    destTc = destTc,
                    destEn = destEn,
                    descTc = descTc,
                    descEn = descEn,
                    remarksTc = null,
                    remarksEn = null,
                    isCircular = false,
                    isOvernight = false,
                    isSpecial = false,
                    searchKey = searchKey,
                    sortKey = sortKey,
                    sourceTimestamp = sourceTimestamp,
                    syncedAt = syncStartAt
                )

                routes += TransitRouteEntity(
                    operatorCode = OPERATOR_CODE,
                    routeNo = routeId,
                    bound = "I",
                    serviceType = SERVICE_TYPE_DEFAULT,
                    mode = MODE_FERRY,
                    region = null,
                    apiRouteId = routeId,
                    apiBound = "inbound",
                    lineRef = null,
                    origTc = destTc,
                    origEn = destEn,
                    destTc = origTc,
                    destEn = origEn,
                    descTc = descTc,
                    descEn = descEn,
                    remarksTc = null,
                    remarksEn = null,
                    isCircular = false,
                    isOvernight = false,
                    isSpecial = false,
                    searchKey = searchKey,
                    sortKey = sortKey,
                    sourceTimestamp = sourceTimestamp,
                    syncedAt = syncStartAt
                )

                val pierPair = ROUTE_PIER_MAP[routeId]
                if (pierPair != null) {
                    val (origPierId, destPierId) = pierPair
                    routeStops += TransitRouteStopEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = routeId,
                        bound = "O",
                        serviceType = SERVICE_TYPE_DEFAULT,
                        seq = 1,
                        stopId = origPierId,
                        sourceTimestamp = sourceTimestamp,
                        syncedAt = syncStartAt
                    )
                    routeStops += TransitRouteStopEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = routeId,
                        bound = "O",
                        serviceType = SERVICE_TYPE_DEFAULT,
                        seq = 2,
                        stopId = destPierId,
                        sourceTimestamp = sourceTimestamp,
                        syncedAt = syncStartAt
                    )
                    routeStops += TransitRouteStopEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = routeId,
                        bound = "I",
                        serviceType = SERVICE_TYPE_DEFAULT,
                        seq = 1,
                        stopId = destPierId,
                        sourceTimestamp = sourceTimestamp,
                        syncedAt = syncStartAt
                    )
                    routeStops += TransitRouteStopEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = routeId,
                        bound = "I",
                        serviceType = SERVICE_TYPE_DEFAULT,
                        seq = 2,
                        stopId = origPierId,
                        sourceTimestamp = sourceTimestamp,
                        syncedAt = syncStartAt
                    )
                }
            }

            return ParsedHkkfRoutes(
                routes = routes.distinctBy { it.routeKey },
                routeStops = routeStops.distinctBy { "${it.routeNo}|${it.bound}|${it.serviceType}|${it.seq}" },
                routeIds = routeIds.distinct()
            )
        }

        internal fun mapPierDto(
            dto: HkkfPierDto,
            fallbackPierId: String,
            syncStartAt: Long,
            sourceTimestamp: String?
        ): TransitStopEntity? {
            val pierId = dto.pierId.asIdStringOrNullLenient() ?: fallbackPierId
            val nameTc = dto.nameTc.trimmedOrEmpty()
            val nameEn = dto.nameEn.trimmedOrEmpty()
            if (nameTc.isEmpty() && nameEn.isEmpty()) return null
            return TransitStopEntity(
                operatorCode = OPERATOR_CODE,
                stopId = pierId,
                stopCode = null,
                mode = MODE_FERRY,
                nameTc = nameTc.ifEmpty { nameEn },
                nameEn = nameEn.ifEmpty { nameTc },
                locationTc = null,
                locationEn = null,
                lat = dto.lat.asDoubleOrNullLenient(),
                lng = dto.lng.asDoubleOrNullLenient(),
                enabled = true,
                remarksTc = null,
                remarksEn = null,
                sourceTimestamp = sourceTimestamp,
                syncedAt = syncStartAt
            )
        }

        /**
         * Strips broken leading CSS/HTML fragments (`rgb(...);">`), HTML tags, and entities
         * observed in HKKF's live timetable CSV remarks.
         */
        internal fun cleanRemarkHtml(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            var s = raw.trim()
            val firstLt = s.indexOf('<')
            val firstCloseAttr = s.indexOf("\">")
            if (firstCloseAttr >= 0 && (firstLt == -1 || firstCloseAttr < firstLt)) {
                s = LEADING_BROKEN_STYLE_REGEX.replaceFirst(s, "")
            }
            s = s.replace(Regex("""</?span[^>]*>""", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            s = HTML_TAG_REGEX.replace(s, "")
            s = s.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace('\u00A0', ' ')
            return s.lines()
                .map { MULTI_SPACE_REGEX.replace(it.trim(), " ") }
                .filter { it.isNotEmpty() && !it.equals("Remarks:", ignoreCase = true) }
                .joinToString("\n")
        }

        private fun extractLegendMap(cleanedRemark: String): Map<String, String> {
            if (cleanedRemark.isEmpty()) return emptyMap()
            val result = linkedMapOf<String, String>()
            // Some routes glue markers together on a single line (e.g. "@ 必要時加班服務^ 尾班船...").
            val normalized = cleanedRemark
                .replace("{ }", "{}")
                .replace("🞁", "▲")
                .replace(Regex("""(?<!^)(?<!\n)(?=[@^#*▲]|\{\})"""), "\n")

            for (line in normalized.lines()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val matchedSymbol = MARKER_SYMBOLS.firstOrNull { trimmed.startsWith(it) }
                if (matchedSymbol != null) {
                    result[matchedSymbol] = MULTI_SPACE_REGEX.replace(trimmed, " ")
                }
            }
            return result
        }

        private fun resolveSailingRemark(
            markers: List<String>,
            legend: Map<String, String>,
            fallbackFull: String?
        ): String? {
            if (markers.isEmpty()) return null
            val matched = markers.mapNotNull { marker -> legend[marker] }.distinct()
            if (matched.isNotEmpty()) return matched.joinToString("；")
            val rawPrefix = markers.joinToString("")
            return if (!fallbackFull.isNullOrBlank()) "$rawPrefix ($fallbackFull)" else rawPrefix
        }

        internal fun parseSailingList(rawCell: String): List<Pair<String, List<String>>> {
            if (rawCell.isBlank()) return emptyList()
            val rawItems = SINGLE_QUOTED_ITEM_REGEX.findAll(rawCell)
                .map { it.groupValues[1] }
                .toList()
                .ifEmpty {
                    rawCell.trim().removePrefix("[").removeSuffix("]").split(",")
                }

            val result = mutableListOf<Pair<String, List<String>>>()
            for (item in rawItems) {
                val trimmed = item.trim()
                if (trimmed.isEmpty()) continue
                val timeMatch = TIME_REGEX.find(trimmed) ?: continue
                val hour = timeMatch.groupValues[1].padStart(2, '0')
                val minute = timeMatch.groupValues[2]
                val normalizedTime = "$hour:$minute"

                val markerPart = trimmed.removeRange(timeMatch.range)
                    .replace("🞁", "▲")
                    .replace(" ", "")
                val markers = mutableListOf<String>()
                var remaining = markerPart
                if (remaining.contains("{") && remaining.contains("}")) {
                    markers += "{}"
                    remaining = remaining.replace("{", "").replace("}", "")
                }
                for (ch in remaining) {
                    val sym = ch.toString()
                    if (sym in MARKER_SYMBOLS && sym !in markers) {
                        markers += sym
                    }
                }
                result += normalizedTime to markers
            }
            return result
        }

        internal fun parseTimetableCsv(
            rawCsv: String,
            fallbackRouteId: String,
            fallbackDirection: String,
            syncStartAt: Long
        ): List<TransitHeadwayTimetableEntity> {
            val rows = CsvParser.parse(rawCsv)
            if (rows.size < 2) {
                throw IllegalArgumentException("HKKF timetable CSV 無資料")
            }
            val headers = rows.first().map { it.trim().lowercase() }
            val routeIdx = headers.indexOfFirst { it.contains("route") }
            val dirIdx = headers.indexOfFirst { it.contains("direction") }
            val rmkEnIdx = headers.indexOfFirst { it.contains("remarks_en") }
            val rmkTcIdx = headers.indexOfFirst { it.contains("附註") }
            val monSatIdx = headers.indexOfFirst { it.contains("monday to saturday") || it.contains("星期一至星期六") }
            val sunPhIdx = headers.indexOfFirst { it.contains("sunday") || it.contains("星期日") }

            if (monSatIdx == -1 && sunPhIdx == -1) {
                throw IllegalArgumentException("HKKF timetable CSV 缺少班期欄位")
            }

            val entries = mutableListOf<TransitHeadwayTimetableEntity>()
            val seqCounters = mutableMapOf<String, Int>()

            for (row in rows.drop(1)) {
                val routeNo = row.getOrNull(routeIdx).trimmedOrNull() ?: fallbackRouteId
                val rawDir = (row.getOrNull(dirIdx).trimmedOrNull() ?: fallbackDirection).lowercase()
                val bound = if (rawDir == "inbound") "I" else "O"

                val cleanedRmkEn = cleanRemarkHtml(row.getOrNull(rmkEnIdx))
                val cleanedRmkTc = cleanRemarkHtml(row.getOrNull(rmkTcIdx))
                val legendEn = extractLegendMap(cleanedRmkEn)
                val legendTc = extractLegendMap(cleanedRmkTc)

                val schedulePairs = listOfNotNull(
                    monSatIdx.takeIf { it >= 0 }?.let { Triple("MON_SAT", MASK_MON_SAT to false, row.getOrNull(it).orEmpty()) },
                    sunPhIdx.takeIf { it >= 0 }?.let { Triple("SUN_PH", MASK_SUN to true, row.getOrNull(it).orEmpty()) }
                )

                for ((scheduleType, maskPair, cell) in schedulePairs) {
                    val sailings = parseSailingList(cell)
                    val (weekdayMask, isPh) = maskPair
                    for ((time, markers) in sailings) {
                        val seqKey = "$routeNo|$bound|$scheduleType"
                        val seq = (seqCounters[seqKey] ?: 0) + 1
                        seqCounters[seqKey] = seq
                        entries += TransitHeadwayTimetableEntity(
                            operatorCode = OPERATOR_CODE,
                            routeNo = routeNo,
                            bound = bound,
                            serviceType = SERVICE_TYPE_DEFAULT,
                            scheduleType = scheduleType,
                            entrySeq = seq,
                            weekdayMask = weekdayMask,
                            isPublicHoliday = isPh,
                            startTime = time,
                            endTime = null,
                            freqMin = null,
                            freqMax = null,
                            remarksTc = resolveSailingRemark(markers, legendTc, cleanedRmkTc),
                            remarksEn = resolveSailingRemark(markers, legendEn, cleanedRmkEn),
                            syncedAt = syncStartAt
                        )
                    }
                }
            }
            return entries
        }

        private fun normalizePassengerType(rawEn: String): String {
            val lower = rawEn.trim().lowercase()
            return when {
                lower.startsWith("student_month") || lower.startsWith("student month") -> "student_monthly_ticket"
                lower.startsWith("month_ticket") || lower.startsWith("monthly_ticket") || lower.startsWith("monthly ticket") -> "monthly_ticket"
                lower.startsWith("multi-ride") || lower.startsWith("multi_ride") -> "multi_ride_ticket"
                lower.startsWith("adult") -> "adult"
                lower.contains("under 3") -> "child_under_3"
                lower.startsWith("child") -> "child"
                lower.startsWith("elderly") -> "elderly"
                else -> lower.replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "other" }
            }
        }

        private fun parseFareCell(raw: String?): Pair<Double, Boolean>? {
            val s = raw?.trim().orEmpty()
            if (s.isEmpty() || s == "--" || s == "-") return null
            if (s.contains("free", ignoreCase = true) || s.contains("免費")) {
                return 0.0 to true
            }
            val cleaned = s.replace("$", "").replace("HKD", "", ignoreCase = true).replace(",", "").trim()
            val value = cleaned.toDoubleOrNull() ?: return null
            return value to false
        }

        internal fun parseFareTableCsv(
            rawCsv: String,
            routeId: String,
            syncStartAt: Long
        ): List<TransitFareEntity> {
            val rows = CsvParser.parse(rawCsv)
            if (rows.size < 2) {
                throw IllegalArgumentException("HKKF fare CSV 無資料")
            }
            val headers = rows.first().map { it.trim().lowercase() }
            val typeIdx = headers.indexOfFirst { it.contains("type") || it.contains("票種") }.takeIf { it >= 0 } ?: 0
            val monSatIdx = headers.indexOfFirst { it.contains("monday to saturday") || it.contains("星期一至星期六") }.takeIf { it >= 0 } ?: 1
            val sunPhIdx = headers.indexOfFirst { it.contains("sunday") || it.contains("星期日") }.takeIf { it >= 0 } ?: 2

            val entries = mutableListOf<TransitFareEntity>()
            for (row in rows.drop(1)) {
                val rawType = row.getOrNull(typeIdx).trimmedOrEmpty()
                if (rawType.isEmpty()) continue
                val typeParts = rawType.split("/", limit = 2)
                val labelEn = typeParts[0].trim()
                val labelTc = typeParts.getOrNull(1)?.trim()?.ifEmpty { labelEn } ?: labelEn
                val passengerType = normalizePassengerType(labelEn)

                val monSatRaw = row.getOrNull(monSatIdx)
                val sunPhRaw = row.getOrNull(sunPhIdx)
                val monSatParsed = parseFareCell(monSatRaw)
                val sunPhParsed = parseFareCell(sunPhRaw)

                // Single-price ticket rows (e.g., month_ticket/月票,893) omit the Sunday column.
                if (monSatParsed != null && sunPhRaw.isNullOrBlank()) {
                    val (fare, isFree) = monSatParsed
                    entries += TransitFareEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = routeId,
                        bound = "ALL",
                        serviceType = SERVICE_TYPE_DEFAULT,
                        passengerType = passengerType,
                        ferryType = "ALL",
                        dayCategory = "ALL",
                        fareHkd = fare,
                        remarksTc = if (isFree) "$labelTc（免費）" else labelTc,
                        remarksEn = if (isFree) "$labelEn (Free)" else labelEn,
                        syncedAt = syncStartAt
                    )
                } else {
                    if (monSatParsed != null) {
                        val (fare, isFree) = monSatParsed
                        entries += TransitFareEntity(
                            operatorCode = OPERATOR_CODE,
                            routeNo = routeId,
                            bound = "ALL",
                            serviceType = SERVICE_TYPE_DEFAULT,
                            passengerType = passengerType,
                            ferryType = "ALL",
                            dayCategory = "MON_SAT",
                            fareHkd = fare,
                            remarksTc = if (isFree) "$labelTc（免費）" else labelTc,
                            remarksEn = if (isFree) "$labelEn (Free)" else labelEn,
                            syncedAt = syncStartAt
                        )
                    }
                    if (sunPhParsed != null) {
                        val (fare, isFree) = sunPhParsed
                        entries += TransitFareEntity(
                            operatorCode = OPERATOR_CODE,
                            routeNo = routeId,
                            bound = "ALL",
                            serviceType = SERVICE_TYPE_DEFAULT,
                            passengerType = passengerType,
                            ferryType = "ALL",
                            dayCategory = "SUN_PH",
                            fareHkd = fare,
                            remarksTc = if (isFree) "$labelTc（免費）" else labelTc,
                            remarksEn = if (isFree) "$labelEn (Free)" else labelEn,
                            syncedAt = syncStartAt
                        )
                    }
                }
            }
            return entries.distinctBy {
                "${it.routeNo}|${it.bound}|${it.serviceType}|${it.passengerType}|${it.ferryType}|${it.dayCategory}"
            }
        }
    }
}
