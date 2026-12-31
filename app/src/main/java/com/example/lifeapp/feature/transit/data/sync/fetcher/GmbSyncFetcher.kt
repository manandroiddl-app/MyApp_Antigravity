package com.example.lifeapp.feature.transit.data.sync.fetcher

import androidx.room.withTransaction
import com.example.lifeapp.data.local.AppDatabase
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitScheduleDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.example.lifeapp.feature.transit.data.local.entity.TransitHeadwayTimetableEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitSyncStateEntity
import com.example.lifeapp.feature.transit.data.remote.gmb.GmbApiService
import com.example.lifeapp.feature.transit.data.sync.OperatorSyncResult
import com.example.lifeapp.feature.transit.data.sync.PendingRetryPlan
import com.example.lifeapp.feature.transit.data.sync.SyncMode
import com.example.lifeapp.feature.transit.data.sync.TransitDatasets
import com.example.lifeapp.feature.transit.data.sync.TransitRetryPolicy
import com.example.lifeapp.feature.transit.data.sync.TransitSyncStatus
import com.example.lifeapp.feature.transit.data.sync.util.RateLimitedExecutor
import com.example.lifeapp.feature.transit.data.sync.util.trimmedOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GmbSyncFetcher @Inject constructor(
    private val apiService: GmbApiService,
    private val database: AppDatabase,
    private val routeDao: TransitRouteDao,
    private val stopDao: TransitStopDao,
    private val routeStopDao: TransitRouteStopDao,
    private val scheduleDao: TransitScheduleDao,
    private val syncStateDao: TransitSyncStateDao,
    private val rateLimitedExecutor: RateLimitedExecutor
) : OperatorSyncFetcher {

    override val operatorCode: String = "GMB"

    companion object {
        private const val HOST = "data.etagmb.gov.hk"
        private const val MAIN_LIMITER_KEY = "GMB:main"
        private const val COOLDOWN_LIMITER_KEY = "GMB:cooldown"
        private const val FINAL_RETRY_LIMITER_KEY = "GMB:finalRetry"
        private const val MAX_CONCURRENCY = 6
        private const val COOLDOWN_RETRY_CONCURRENCY = 2
        private const val FINAL_RETRY_CONCURRENCY = 1
        private const val MAX_ATTEMPTS = 5
        private const val FINAL_RETRY_ATTEMPTS = 3
        private const val BASE_RETRY_DELAY_MS = 1_000L
        private const val FINAL_RETRY_BASE_DELAY_MS = 2_000L
        private const val MAX_RETRY_DELAY_MS = 15_000L
        // Cool-down retry passes after each burst: 3s -> 6s -> 9s.
        private val COOLDOWN_RETRY_DELAYS_MS = listOf(3_000L, 6_000L, 9_000L)
        private const val MAX_ERROR_DETAILS = 25
        private const val MIN_KEEP_RATIO = 0.5
        private const val CHUNK_SIZE = 500

        internal fun formatFailureDetails(
            failures: Map<String, String>,
            maxItems: Int = MAX_ERROR_DETAILS
        ): String {
            if (failures.isEmpty()) return ""
            val sorted = failures.entries.sortedBy { it.key }
            val shown = sorted.take(maxItems).joinToString(", ") { (id, reason) -> "$id($reason)" }
            val remaining = sorted.size - maxItems
            return if (remaining > 0) " [$shown, +$remaining more]" else " [$shown]"
        }
    }

    override suspend fun sync(
        mode: SyncMode,
        syncStartAt: Long,
        onProgress: (String) -> Unit
    ): OperatorSyncResult {
        val prevRoutesState = syncStateDao.get(operatorCode, TransitDatasets.ROUTES)
        val prevHeadwaysState = syncStateDao.get(operatorCode, TransitDatasets.TIMETABLES)
        val prevRouteStopsState = syncStateDao.get(operatorCode, TransitDatasets.ROUTE_STOPS)
        val prevStopsState = syncStateDao.get(operatorCode, TransitDatasets.STOPS)

        val prevRouteCount = routeDao.countByOperator(operatorCode)
        val prevHeadwayCount = scheduleDao.countHeadwaysByOperator(operatorCode)
        val prevRouteStopCount = routeStopDao.countByOperator(operatorCode)
        val prevStopCount = stopDao.countByOperator(operatorCode)

        markSyncing(TransitDatasets.ROUTES, prevRoutesState, syncStartAt)
        markSyncing(TransitDatasets.TIMETABLES, prevHeadwaysState, syncStartAt)
        markSyncing(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt)
        markSyncing(TransitDatasets.STOPS, prevStopsState, syncStartAt)

        // Step 1: Fetch all route codes grouped by region (HKI / KLN / NT) in one call.
        onProgress("GMB 路線列表")
        val routeListResponse = try {
            rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = MAX_CONCURRENCY,
                limiterKey = MAIN_LIMITER_KEY,
                hostMaxConcurrency = MAX_CONCURRENCY,
                maxAttempts = MAX_ATTEMPTS,
                baseDelayMs = BASE_RETRY_DELAY_MS,
                maxDelayMs = MAX_RETRY_DELAY_MS
            ) {
                apiService.getAllRoutes(
                    ifNoneMatch = if (mode == SyncMode.ONGOING_SYNC) prevRoutesState?.etag else null
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            database.withTransaction {
                saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg)
                saveFailed(TransitDatasets.TIMETABLES, prevHeadwaysState, syncStartAt, "跳過：$msg")
                saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, "跳過：$msg")
                saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, "跳過：$msg")
            }
            return OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = "GMB: failed",
                errorMessage = msg,
                retryPlan = PendingRetryPlan.Gmb(
                    syncStartAt = syncStartAt,
                    fullRetry = true,
                    prevRouteCount = prevRouteCount,
                    prevHeadwayCount = prevHeadwayCount,
                    prevRouteStopCount = prevRouteStopCount,
                    prevStopCount = prevStopCount,
                    prevRoutesState = prevRoutesState,
                    prevHeadwaysState = prevHeadwaysState,
                    prevRouteStopsState = prevRouteStopsState,
                    prevStopsState = prevStopsState
                ),
                hasRetryableFailures = true
            )
        }

        if (routeListResponse.code() == 304 && mode == SyncMode.ONGOING_SYNC && prevRoutesState != null) {
            database.withTransaction {
                saveSuccess(TransitDatasets.ROUTES, syncStartAt, prevRoutesState.remoteTimestamp, prevRoutesState.etag, prevRoutesState.rowCount)
                prevHeadwaysState?.let {
                    saveSuccess(TransitDatasets.TIMETABLES, syncStartAt, it.remoteTimestamp, it.etag, it.rowCount)
                }
                prevRouteStopsState?.let {
                    saveSuccess(TransitDatasets.ROUTE_STOPS, syncStartAt, it.remoteTimestamp, it.etag, it.rowCount)
                }
                prevStopsState?.let {
                    saveSuccess(TransitDatasets.STOPS, syncStartAt, it.remoteTimestamp, it.etag, it.rowCount)
                }
            }
            return OperatorSyncResult(operatorCode, succeeded = true, summary = "GMB: not modified (304)")
        }

        if (!routeListResponse.isSuccessful) {
            val code = routeListResponse.code()
            val retryable = TransitRetryPolicy.isRetryableHttpCode(code)
            val msg = "HTTP $code ${routeListResponse.message()}"
            database.withTransaction {
                saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg)
                saveFailed(TransitDatasets.TIMETABLES, prevHeadwaysState, syncStartAt, "跳過：$msg")
                saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, "跳過：$msg")
                saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, "跳過：$msg")
            }
            return OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = "GMB: failed",
                errorMessage = msg,
                retryPlan = if (retryable) {
                    PendingRetryPlan.Gmb(
                        syncStartAt = syncStartAt,
                        fullRetry = true,
                        prevRouteCount = prevRouteCount,
                        prevHeadwayCount = prevHeadwayCount,
                        prevRouteStopCount = prevRouteStopCount,
                        prevStopCount = prevStopCount,
                        prevRoutesState = prevRoutesState,
                        prevHeadwaysState = prevHeadwaysState,
                        prevRouteStopsState = prevRouteStopsState,
                        prevStopsState = prevStopsState
                    )
                } else null,
                hasRetryableFailures = retryable
            )
        }

        val routeListBody = routeListResponse.body()
        val routesRemoteTs = routeListBody?.data?.dataTimestamp.trimmedOrNull()
            ?: routeListBody?.generatedTimestamp.trimmedOrNull()
        val routesEtag = routeListResponse.headers()["ETag"].trimmedOrNull()

        val routeRequests = buildList {
            routeListBody?.data?.routes.orEmpty().forEach { (rawRegion, codes) ->
                val region = rawRegion.trimmedOrNull()?.uppercase() ?: return@forEach
                codes.forEach { rawCode ->
                    val code = rawCode.trimmedOrNull() ?: return@forEach
                    add(region to code)
                }
            }
        }.distinct()

        // Step 2: Fetch route variants & headways for each (region, route_code).
        val allRoutes = Collections.synchronizedList(mutableListOf<TransitRouteEntity>())
        val allHeadways = Collections.synchronizedList(mutableListOf<TransitHeadwayTimetableEntity>())
        val routeNoById = ConcurrentHashMap<String, String>()
        val routeStopKeys = ConcurrentHashMap.newKeySet<String>() // "routeId|routeSeq"
        val failedRouteCodes = ConcurrentHashMap<String, String>() // "region|routeCode"
        val processedRouteCodes = AtomicInteger(0)
        val totalRouteCodes = routeRequests.size

        if (totalRouteCodes > 0) {
            onProgress("GMB 路線 0/$totalRouteCodes")
            coroutineScope {
                routeRequests.map { (region, routeCode) ->
                    async {
                        val failure = fetchRouteDetail(
                            region = region,
                            routeCode = routeCode,
                            syncStartAt = syncStartAt,
                            allRoutes = allRoutes,
                            allHeadways = allHeadways,
                            routeNoById = routeNoById,
                            routeStopKeys = routeStopKeys,
                            limiterKey = MAIN_LIMITER_KEY,
                            maxConcurrency = MAX_CONCURRENCY,
                            maxAttempts = MAX_ATTEMPTS,
                            baseDelayMs = BASE_RETRY_DELAY_MS
                        )
                        val key = "$region|$routeCode"
                        if (failure != null) {
                            failedRouteCodes[key] = failure
                        } else {
                            failedRouteCodes.remove(key)
                        }

                        val done = processedRouteCodes.incrementAndGet()
                        if (done == 1 || done == totalRouteCodes || done % 20 == 0) {
                            onProgress("GMB 路線 $done/$totalRouteCodes")
                        }
                    }
                }.awaitAll()
            }

            // Cool-down retry passes for any failed route-detail calls (3s -> 6s -> 9s).
            for ((passIndex, waitMs) in COOLDOWN_RETRY_DELAYS_MS.withIndex()) {
                val pending = failedRouteCodes.keys.toList()
                if (pending.isEmpty()) break
                onProgress("GMB 路線重試 ${passIndex + 1}/${COOLDOWN_RETRY_DELAYS_MS.size} (${pending.size}) ${waitMs / 1000L}s")
                delay(waitMs)
                coroutineScope {
                    pending.map { key ->
                        async {
                            val sep = key.indexOf('|')
                            if (sep <= 0) {
                                failedRouteCodes.remove(key)
                                return@async
                            }
                            val region = key.substring(0, sep)
                            val routeCode = key.substring(sep + 1)
                            val failure = fetchRouteDetail(
                                region = region,
                                routeCode = routeCode,
                                syncStartAt = syncStartAt,
                                allRoutes = allRoutes,
                                allHeadways = allHeadways,
                                routeNoById = routeNoById,
                                routeStopKeys = routeStopKeys,
                                limiterKey = COOLDOWN_LIMITER_KEY,
                                maxConcurrency = COOLDOWN_RETRY_CONCURRENCY,
                                maxAttempts = 2,
                                baseDelayMs = 1_500L
                            )
                            if (failure != null) {
                                failedRouteCodes[key] = failure
                            } else {
                                failedRouteCodes.remove(key)
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        val dedupedRoutes = allRoutes.distinctBy { it.routeKey }
        val dedupedHeadways = allHeadways.distinctBy {
            "${it.routeNo}|${it.bound}|${it.serviceType}|${it.scheduleType}|${it.entrySeq}"
        }

        // Step 3: Fetch route-stops for each discovered (route_id, route_seq).
        val allRouteStops = Collections.synchronizedList(mutableListOf<TransitRouteStopEntity>())
        val uniqueStopIds = ConcurrentHashMap.newKeySet<String>()
        val stopNamesById = ConcurrentHashMap<String, Pair<String, String>>()
        val failedRouteStops = ConcurrentHashMap<String, String>() // "routeId|routeSeq"
        val orderedRouteStopKeys = routeStopKeys.sorted()
        val processedRouteStops = AtomicInteger(0)
        val totalRouteStops = orderedRouteStopKeys.size

        if (totalRouteStops > 0) {
            onProgress("GMB 序 0/$totalRouteStops")
            coroutineScope {
                orderedRouteStopKeys.map { key ->
                    async {
                        val failure = fetchSingleRouteStopByKey(
                            key = key,
                            routeNoById = routeNoById,
                            syncStartAt = syncStartAt,
                            allRouteStops = allRouteStops,
                            uniqueStopIds = uniqueStopIds,
                            stopNamesById = stopNamesById,
                            limiterKey = MAIN_LIMITER_KEY,
                            maxConcurrency = MAX_CONCURRENCY,
                            maxAttempts = MAX_ATTEMPTS,
                            baseDelayMs = BASE_RETRY_DELAY_MS
                        )
                        if (failure != null) {
                            failedRouteStops[key] = failure
                        } else {
                            failedRouteStops.remove(key)
                        }

                        val done = processedRouteStops.incrementAndGet()
                        if (done == 1 || done == totalRouteStops || done % 20 == 0) {
                            onProgress("GMB 序 $done/$totalRouteStops")
                        }
                    }
                }.awaitAll()
            }

            // Cool-down retry passes for any failed route-stop calls (3s -> 6s -> 9s).
            for ((passIndex, waitMs) in COOLDOWN_RETRY_DELAYS_MS.withIndex()) {
                val pending = failedRouteStops.keys.toList()
                if (pending.isEmpty()) break
                onProgress("GMB 序重試 ${passIndex + 1}/${COOLDOWN_RETRY_DELAYS_MS.size} (${pending.size}) ${waitMs / 1000L}s")
                delay(waitMs)
                coroutineScope {
                    pending.map { key ->
                        async {
                            val failure = fetchSingleRouteStopByKey(
                                key = key,
                                routeNoById = routeNoById,
                                syncStartAt = syncStartAt,
                                allRouteStops = allRouteStops,
                                uniqueStopIds = uniqueStopIds,
                                stopNamesById = stopNamesById,
                                limiterKey = COOLDOWN_LIMITER_KEY,
                                maxConcurrency = COOLDOWN_RETRY_CONCURRENCY,
                                maxAttempts = 2,
                                baseDelayMs = 1_500L
                            )
                            if (failure != null) {
                                failedRouteStops[key] = failure
                            } else {
                                failedRouteStops.remove(key)
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        val dedupedRouteStops = allRouteStops.distinctBy {
            "${it.routeNo}|${it.bound}|${it.serviceType}|${it.seq}"
        }

        // Step 4: Fetch stop coordinates/status for each unique stop_id.
        val stopIdsToFetch = if (mode == SyncMode.ONGOING_SYNC) {
            val existingIds = stopDao.getExistingStopIds(operatorCode).toHashSet()
            uniqueStopIds.filterNot { it in existingIds }
        } else {
            uniqueStopIds.toList()
        }

        val fetchedStops = Collections.synchronizedList(mutableListOf<TransitStopEntity>())
        val failedStops = ConcurrentHashMap<String, String>()
        val processedStops = AtomicInteger(0)
        val totalStopsToFetch = stopIdsToFetch.size

        if (totalStopsToFetch > 0) {
            onProgress("GMB 站 0/$totalStopsToFetch")
            coroutineScope {
                stopIdsToFetch.map { stopId ->
                    async {
                        val failure = fetchSingleStop(
                            stopId = stopId,
                            stopNamesById = stopNamesById,
                            syncStartAt = syncStartAt,
                            fetchedStops = fetchedStops,
                            limiterKey = MAIN_LIMITER_KEY,
                            maxConcurrency = MAX_CONCURRENCY,
                            maxAttempts = MAX_ATTEMPTS,
                            baseDelayMs = BASE_RETRY_DELAY_MS
                        )
                        if (failure != null) {
                            failedStops[stopId] = failure
                        } else {
                            failedStops.remove(stopId)
                        }

                        val done = processedStops.incrementAndGet()
                        if (done == 1 || done == totalStopsToFetch || done % 50 == 0) {
                            onProgress("GMB 站 $done/$totalStopsToFetch")
                        }
                    }
                }.awaitAll()
            }

            // Cool-down retry passes for any failed stop calls (3s -> 6s -> 9s).
            for ((passIndex, waitMs) in COOLDOWN_RETRY_DELAYS_MS.withIndex()) {
                val pending = failedStops.keys.toList()
                if (pending.isEmpty()) break
                onProgress("GMB 站重試 ${passIndex + 1}/${COOLDOWN_RETRY_DELAYS_MS.size} (${pending.size}) ${waitMs / 1000L}s")
                delay(waitMs)
                coroutineScope {
                    pending.map { stopId ->
                        async {
                            val failure = fetchSingleStop(
                                stopId = stopId,
                                stopNamesById = stopNamesById,
                                syncStartAt = syncStartAt,
                                fetchedStops = fetchedStops,
                                limiterKey = COOLDOWN_LIMITER_KEY,
                                maxConcurrency = COOLDOWN_RETRY_CONCURRENCY,
                                maxAttempts = 2,
                                baseDelayMs = 1_500L
                            )
                            if (failure != null) {
                                failedStops[stopId] = failure
                            } else {
                                failedStops.remove(stopId)
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        val dedupedStops = fetchedStops.distinctBy { it.stopId }
        val routeFailures = failedRouteCodes.size
        val routeStopFailures = failedRouteStops.size
        val stopFailures = failedStops.size

        // Step 5: Single atomic transaction commit (WAL keeps old snapshot visible until COMMIT).
        onProgress("GMB 寫入DB")
        val errors = mutableListOf<String>()
        var savedRouteCount = prevRoutesState?.rowCount ?: 0
        var savedHeadwayCount = prevHeadwaysState?.rowCount ?: 0
        var savedRouteStopCount = prevRouteStopsState?.rowCount ?: 0
        var savedStopCount = prevStopsState?.rowCount ?: 0

        database.withTransaction {
            if (routeFailures == 0) {
                val routePrune = routeDao.replaceOperatorRoutes(
                    operatorCode = operatorCode,
                    routes = dedupedRoutes,
                    cutoffSyncedAt = syncStartAt,
                    minKeepRatio = MIN_KEEP_RATIO,
                    chunkSize = CHUNK_SIZE
                )
                if (routePrune == -1) {
                    val msg = "路線數量異常下降 (${dedupedRoutes.size} < 舊資料 50%)，已保留舊資料"
                    errors += "ROUTES: $msg"
                    saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg)
                } else {
                    savedRouteCount = dedupedRoutes.size
                    saveSuccess(TransitDatasets.ROUTES, syncStartAt, routesRemoteTs, routesEtag, savedRouteCount)
                }

                val headwayPrune = scheduleDao.replaceOperatorHeadways(
                    operatorCode = operatorCode,
                    entries = dedupedHeadways,
                    cutoffSyncedAt = syncStartAt,
                    minKeepRatio = MIN_KEEP_RATIO,
                    chunkSize = CHUNK_SIZE
                )
                if (headwayPrune == -1) {
                    val msg = "班次數量異常下降 (${dedupedHeadways.size} < 舊資料 50%)，已保留舊資料"
                    errors += "TIMETABLES: $msg"
                    saveFailed(TransitDatasets.TIMETABLES, prevHeadwaysState, syncStartAt, msg)
                } else {
                    savedHeadwayCount = dedupedHeadways.size
                    saveSuccess(TransitDatasets.TIMETABLES, syncStartAt, routesRemoteTs, null, savedHeadwayCount)
                }
            } else {
                dedupedRoutes.chunked(CHUNK_SIZE).forEach { routeDao.upsertAll(it) }
                dedupedHeadways.chunked(CHUNK_SIZE).forEach { scheduleDao.upsertHeadways(it) }
                savedRouteCount = routeDao.countByOperator(operatorCode)
                savedHeadwayCount = scheduleDao.countHeadwaysByOperator(operatorCode)
                val msg = "$routeFailures route calls failed; stale prune skipped${formatFailureDetails(failedRouteCodes)}"
                errors += "ROUTES: $msg"
                saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg, rowCountOverride = savedRouteCount)
                saveFailed(TransitDatasets.TIMETABLES, prevHeadwaysState, syncStartAt, msg, rowCountOverride = savedHeadwayCount)
            }

            if (routeFailures == 0 && routeStopFailures == 0) {
                val routeStopPrune = routeStopDao.replaceOperatorRouteStops(
                    operatorCode = operatorCode,
                    routeStops = dedupedRouteStops,
                    cutoffSyncedAt = syncStartAt,
                    minKeepRatio = MIN_KEEP_RATIO,
                    chunkSize = CHUNK_SIZE
                )
                if (routeStopPrune == -1) {
                    val msg = "站序數量異常下降 (${dedupedRouteStops.size} < 舊資料 50%)，已保留舊資料"
                    errors += "ROUTE_STOPS: $msg"
                    saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, msg)
                } else {
                    savedRouteStopCount = dedupedRouteStops.size
                    saveSuccess(TransitDatasets.ROUTE_STOPS, syncStartAt, routesRemoteTs, null, savedRouteStopCount)
                }
            } else {
                dedupedRouteStops.chunked(CHUNK_SIZE).forEach { routeStopDao.upsertAll(it) }
                savedRouteStopCount = routeStopDao.countByOperator(operatorCode)
                val msg = if (routeStopFailures > 0) {
                    "$routeFailures route / $routeStopFailures route-stop calls failed; stale prune skipped${formatFailureDetails(failedRouteStops)}"
                } else {
                    "$routeFailures route calls failed; route-stop stale prune skipped${formatFailureDetails(failedRouteCodes)}"
                }
                errors += "ROUTE_STOPS: $msg"
                saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, msg, rowCountOverride = savedRouteStopCount)
            }

            if (mode == SyncMode.FULL_REFRESH && routeFailures == 0 && routeStopFailures == 0 && stopFailures == 0) {
                val stopPrune = stopDao.replaceOperatorStops(
                    operatorCode = operatorCode,
                    stops = dedupedStops,
                    cutoffSyncedAt = syncStartAt,
                    hardDeleteStale = false,
                    minKeepRatio = MIN_KEEP_RATIO,
                    chunkSize = CHUNK_SIZE
                )
                if (stopPrune == -1) {
                    val msg = "車站數量異常下降 (${dedupedStops.size} < 舊資料 50%)，已保留舊資料"
                    errors += "STOPS: $msg"
                    saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, msg)
                } else {
                    savedStopCount = dedupedStops.size
                    saveSuccess(TransitDatasets.STOPS, syncStartAt, routesRemoteTs, null, savedStopCount)
                }
            } else {
                if (dedupedStops.isNotEmpty()) {
                    dedupedStops.chunked(CHUNK_SIZE).forEach { stopDao.upsertAll(it) }
                }
                savedStopCount = stopDao.countByOperator(operatorCode)
                if (stopFailures > 0 || routeFailures > 0 || routeStopFailures > 0) {
                    val msg = if (stopFailures > 0) {
                        "$stopFailures stop calls failed; stale disable skipped${formatFailureDetails(failedStops)}"
                    } else {
                        "$routeFailures route / $routeStopFailures route-stop calls failed; stop stale disable skipped"
                    }
                    errors += "STOPS: $msg"
                    saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, msg, rowCountOverride = savedStopCount)
                } else {
                    saveSuccess(TransitDatasets.STOPS, syncStartAt, routesRemoteTs, null, savedStopCount)
                }
            }
        }

        val summary = "GMB: routes=$savedRouteCount, headways=$savedHeadwayCount, stops=$savedStopCount, routeStops=$savedRouteStopCount"
        return if (errors.isEmpty()) {
            OperatorSyncResult(operatorCode, succeeded = true, summary = summary)
        } else {
            val retryableRoutes = failedRouteCodes.filterValues(TransitRetryPolicy::isRetryableFailureToken)
            val nonRetryableRoutes = failedRouteCodes.filterKeys { it !in retryableRoutes }
            val retryableRouteStops = failedRouteStops.filterValues(TransitRetryPolicy::isRetryableFailureToken)
            val nonRetryableRouteStops = failedRouteStops.filterKeys { it !in retryableRouteStops }
            val retryableStops = failedStops.filterValues(TransitRetryPolicy::isRetryableFailureToken)
            val nonRetryableStops = failedStops.filterKeys { it !in retryableStops }
            val hasRetryable = retryableRoutes.isNotEmpty() || retryableRouteStops.isNotEmpty() || retryableStops.isNotEmpty()

            val retryPlan = if (hasRetryable) {
                val neededRouteIds = retryableRouteStops.keys.mapNotNull { it.substringBefore('|').takeIf(String::isNotEmpty) }.toSet()
                val minimalRouteNoById = routeNoById.filterKeys { it in neededRouteIds }
                val minimalStopNames = stopNamesById.filterKeys { it in retryableStops }
                PendingRetryPlan.Gmb(
                    syncStartAt = syncStartAt,
                    fullRetry = false,
                    failedRouteCodes = retryableRoutes.keys.toSet(),
                    failedRouteStopKeys = retryableRouteStops.keys.toSet(),
                    failedStopIds = retryableStops.keys.toSet(),
                    failedStopNames = minimalStopNames,
                    routeNoById = minimalRouteNoById,
                    nonRetryableRouteErrors = nonRetryableRoutes.toMap(),
                    nonRetryableRouteStopErrors = nonRetryableRouteStops.toMap(),
                    nonRetryableStopErrors = nonRetryableStops.toMap(),
                    routesRemoteTs = routesRemoteTs,
                    routesEtag = routesEtag,
                    prevRouteCount = prevRouteCount,
                    prevHeadwayCount = prevHeadwayCount,
                    prevRouteStopCount = prevRouteStopCount,
                    prevStopCount = prevStopCount,
                    prevRoutesState = prevRoutesState,
                    prevHeadwaysState = prevHeadwaysState,
                    prevRouteStopsState = prevRouteStopsState,
                    prevStopsState = prevStopsState
                )
            } else null

            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = summary,
                errorMessage = errors.joinToString("; "),
                retryPlan = retryPlan,
                hasRetryableFailures = hasRetryable
            )
        }
    }

    override suspend fun retryPending(
        plan: PendingRetryPlan,
        mode: SyncMode,
        onProgress: (String) -> Unit
    ): OperatorSyncResult? {
        if (plan !is PendingRetryPlan.Gmb) return null
        if (plan.fullRetry) {
            val retried = sync(mode, plan.syncStartAt, onProgress)
            return retried.copy(recoveredByRetry = retried.succeeded)
        }

        val syncStartAt = plan.syncStartAt
        val recoveredRoutes = Collections.synchronizedList(mutableListOf<TransitRouteEntity>())
        val recoveredHeadways = Collections.synchronizedList(mutableListOf<TransitHeadwayTimetableEntity>())
        val routeNoById = ConcurrentHashMap<String, String>().apply { putAll(plan.routeNoById) }
        val discoveredRouteStopKeys = ConcurrentHashMap.newKeySet<String>()
        val remainingRouteFailures = ConcurrentHashMap<String, String>().apply {
            putAll(plan.nonRetryableRouteErrors)
        }

        // Step 1: Sequentially retry failed route-detail calls.
        val pendingRouteCodes = plan.failedRouteCodes.sorted()
        if (pendingRouteCodes.isNotEmpty()) {
            onProgress("重試GMB 路線 0/${pendingRouteCodes.size}")
            pendingRouteCodes.forEachIndexed { index, key ->
                val sep = key.indexOf('|')
                if (sep > 0) {
                    val region = key.substring(0, sep)
                    val routeCode = key.substring(sep + 1)
                    val failure = fetchRouteDetail(
                        region = region,
                        routeCode = routeCode,
                        syncStartAt = syncStartAt,
                        allRoutes = recoveredRoutes,
                        allHeadways = recoveredHeadways,
                        routeNoById = routeNoById,
                        routeStopKeys = discoveredRouteStopKeys,
                        limiterKey = FINAL_RETRY_LIMITER_KEY,
                        maxConcurrency = FINAL_RETRY_CONCURRENCY,
                        maxAttempts = FINAL_RETRY_ATTEMPTS,
                        baseDelayMs = FINAL_RETRY_BASE_DELAY_MS
                    )
                    if (failure != null) {
                        remainingRouteFailures[key] = failure
                    }
                }
                val done = index + 1
                if (done == 1 || done == pendingRouteCodes.size || done % 5 == 0) {
                    onProgress("重試GMB 路線 $done/${pendingRouteCodes.size}")
                }
            }
        }

        // Step 2: Sequentially retry failed route-stop calls + any newly discovered variants.
        val routeStopsToRetry = linkedSetOf<String>().apply {
            addAll(plan.failedRouteStopKeys)
            addAll(discoveredRouteStopKeys)
        }.sorted()

        val recoveredRouteStops = Collections.synchronizedList(mutableListOf<TransitRouteStopEntity>())
        val newlyDiscoveredStopIds = ConcurrentHashMap.newKeySet<String>()
        val stopNamesById = ConcurrentHashMap<String, Pair<String, String>>().apply {
            putAll(plan.failedStopNames)
        }
        val remainingRouteStopFailures = ConcurrentHashMap<String, String>().apply {
            putAll(plan.nonRetryableRouteStopErrors)
        }

        if (routeStopsToRetry.isNotEmpty()) {
            onProgress("重試GMB 序 0/${routeStopsToRetry.size}")
            routeStopsToRetry.forEachIndexed { index, key ->
                val failure = fetchSingleRouteStopByKey(
                    key = key,
                    routeNoById = routeNoById,
                    syncStartAt = syncStartAt,
                    allRouteStops = recoveredRouteStops,
                    uniqueStopIds = newlyDiscoveredStopIds,
                    stopNamesById = stopNamesById,
                    limiterKey = FINAL_RETRY_LIMITER_KEY,
                    maxConcurrency = FINAL_RETRY_CONCURRENCY,
                    maxAttempts = FINAL_RETRY_ATTEMPTS,
                    baseDelayMs = FINAL_RETRY_BASE_DELAY_MS
                )
                if (failure != null) {
                    remainingRouteStopFailures[key] = failure
                }
                val done = index + 1
                if (done == 1 || done == routeStopsToRetry.size || done % 5 == 0) {
                    onProgress("重試GMB 序 $done/${routeStopsToRetry.size}")
                }
            }
        }

        // Step 3: Sequentially retry failed stop IDs + any newly discovered stops not yet synced.
        val stopsToRetry = linkedSetOf<String>().apply {
            addAll(plan.failedStopIds)
            if (mode == SyncMode.ONGOING_SYNC) {
                val existingIds = stopDao.getExistingStopIds(operatorCode).toHashSet()
                newlyDiscoveredStopIds.filterNotTo(this) { it in existingIds }
            } else {
                newlyDiscoveredStopIds.forEach { stopId ->
                    val existing = stopDao.getStop(operatorCode, stopId)
                    if (existing == null || existing.syncedAt < syncStartAt) {
                        add(stopId)
                    }
                }
            }
        }.sorted()

        val recoveredStops = Collections.synchronizedList(mutableListOf<TransitStopEntity>())
        val remainingStopFailures = ConcurrentHashMap<String, String>().apply {
            putAll(plan.nonRetryableStopErrors)
        }

        if (stopsToRetry.isNotEmpty()) {
            onProgress("重試GMB 站 0/${stopsToRetry.size}")
            stopsToRetry.forEachIndexed { index, stopId ->
                val failure = fetchSingleStop(
                    stopId = stopId,
                    stopNamesById = stopNamesById,
                    syncStartAt = syncStartAt,
                    fetchedStops = recoveredStops,
                    limiterKey = FINAL_RETRY_LIMITER_KEY,
                    maxConcurrency = FINAL_RETRY_CONCURRENCY,
                    maxAttempts = FINAL_RETRY_ATTEMPTS,
                    baseDelayMs = FINAL_RETRY_BASE_DELAY_MS
                )
                if (failure != null) {
                    remainingStopFailures[stopId] = failure
                }
                val done = index + 1
                if (done == 1 || done == stopsToRetry.size || done % 10 == 0) {
                    onProgress("重試GMB 站 $done/${stopsToRetry.size}")
                }
            }
        }

        // Step 4: Commit recovered rows using original syncStartAt and finalize stale pruning if 0 failures remain.
        onProgress("重試GMB 寫入DB")
        val dedupedRoutes = recoveredRoutes.distinctBy { it.routeKey }
        val dedupedHeadways = recoveredHeadways.distinctBy {
            "${it.routeNo}|${it.bound}|${it.serviceType}|${it.scheduleType}|${it.entrySeq}"
        }
        val dedupedRouteStops = recoveredRouteStops.distinctBy {
            "${it.routeNo}|${it.bound}|${it.serviceType}|${it.seq}"
        }
        val dedupedStops = recoveredStops.distinctBy { it.stopId }

        val errors = mutableListOf<String>()
        var savedRouteCount = plan.prevRouteCount
        var savedHeadwayCount = plan.prevHeadwayCount
        var savedRouteStopCount = plan.prevRouteStopCount
        var savedStopCount = plan.prevStopCount

        database.withTransaction {
            if (dedupedRoutes.isNotEmpty()) {
                dedupedRoutes.chunked(CHUNK_SIZE).forEach { routeDao.upsertAll(it) }
            }
            if (dedupedHeadways.isNotEmpty()) {
                dedupedHeadways.chunked(CHUNK_SIZE).forEach { scheduleDao.upsertHeadways(it) }
            }
            if (dedupedRouteStops.isNotEmpty()) {
                dedupedRouteStops.chunked(CHUNK_SIZE).forEach { routeStopDao.upsertAll(it) }
            }
            if (dedupedStops.isNotEmpty()) {
                dedupedStops.chunked(CHUNK_SIZE).forEach { stopDao.upsertAll(it) }
            }

            if (remainingRouteFailures.isEmpty()) {
                val freshRouteCount = routeDao.countSyncedSince(operatorCode, syncStartAt)
                if (meetsKeepThreshold(freshRouteCount, plan.prevRouteCount)) {
                    routeDao.deleteStaleByOperator(operatorCode, syncStartAt)
                    savedRouteCount = freshRouteCount
                    saveSuccess(TransitDatasets.ROUTES, syncStartAt, plan.routesRemoteTs, plan.routesEtag, savedRouteCount)
                } else {
                    val msg = "路線數量異常下降 ($freshRouteCount < 舊資料 50%)，已保留舊資料"
                    errors += "ROUTES: $msg"
                    saveFailed(TransitDatasets.ROUTES, plan.prevRoutesState, syncStartAt, msg)
                }

                val freshHeadwayCount = scheduleDao.countHeadwaysSyncedSince(operatorCode, syncStartAt)
                if (meetsKeepThreshold(freshHeadwayCount, plan.prevHeadwayCount)) {
                    scheduleDao.deleteStaleHeadways(operatorCode, syncStartAt)
                    savedHeadwayCount = freshHeadwayCount
                    saveSuccess(TransitDatasets.TIMETABLES, syncStartAt, plan.routesRemoteTs, null, savedHeadwayCount)
                } else {
                    val msg = "班次數量異常下降 ($freshHeadwayCount < 舊資料 50%)，已保留舊資料"
                    errors += "TIMETABLES: $msg"
                    saveFailed(TransitDatasets.TIMETABLES, plan.prevHeadwaysState, syncStartAt, msg)
                }
            } else {
                savedRouteCount = routeDao.countByOperator(operatorCode)
                savedHeadwayCount = scheduleDao.countHeadwaysByOperator(operatorCode)
                val msg = "${remainingRouteFailures.size} route calls failed after retry; stale prune skipped${formatFailureDetails(remainingRouteFailures)}"
                errors += "ROUTES: $msg"
                saveFailed(TransitDatasets.ROUTES, plan.prevRoutesState, syncStartAt, msg, rowCountOverride = savedRouteCount)
                saveFailed(TransitDatasets.TIMETABLES, plan.prevHeadwaysState, syncStartAt, msg, rowCountOverride = savedHeadwayCount)
            }

            if (remainingRouteFailures.isEmpty() && remainingRouteStopFailures.isEmpty()) {
                val freshRouteStopCount = routeStopDao.countSyncedSince(operatorCode, syncStartAt)
                if (meetsKeepThreshold(freshRouteStopCount, plan.prevRouteStopCount)) {
                    routeStopDao.deleteStaleByOperator(operatorCode, syncStartAt)
                    savedRouteStopCount = freshRouteStopCount
                    saveSuccess(TransitDatasets.ROUTE_STOPS, syncStartAt, plan.routesRemoteTs, null, savedRouteStopCount)
                } else {
                    val msg = "站序數量異常下降 ($freshRouteStopCount < 舊資料 50%)，已保留舊資料"
                    errors += "ROUTE_STOPS: $msg"
                    saveFailed(TransitDatasets.ROUTE_STOPS, plan.prevRouteStopsState, syncStartAt, msg)
                }
            } else {
                savedRouteStopCount = routeStopDao.countByOperator(operatorCode)
                val msg = if (remainingRouteStopFailures.isNotEmpty()) {
                    "${remainingRouteFailures.size} route / ${remainingRouteStopFailures.size} route-stop calls failed after retry; stale prune skipped${formatFailureDetails(remainingRouteStopFailures)}"
                } else {
                    "${remainingRouteFailures.size} route calls failed after retry; route-stop stale prune skipped${formatFailureDetails(remainingRouteFailures)}"
                }
                errors += "ROUTE_STOPS: $msg"
                saveFailed(TransitDatasets.ROUTE_STOPS, plan.prevRouteStopsState, syncStartAt, msg, rowCountOverride = savedRouteStopCount)
            }

            if (mode == SyncMode.FULL_REFRESH &&
                remainingRouteFailures.isEmpty() &&
                remainingRouteStopFailures.isEmpty() &&
                remainingStopFailures.isEmpty()
            ) {
                val freshStopCount = stopDao.countSyncedSince(operatorCode, syncStartAt)
                if (meetsKeepThreshold(freshStopCount, plan.prevStopCount)) {
                    stopDao.setDisabledByStaleSync(operatorCode, syncStartAt)
                    savedStopCount = freshStopCount
                    saveSuccess(TransitDatasets.STOPS, syncStartAt, plan.routesRemoteTs, null, savedStopCount)
                } else {
                    val msg = "車站數量異常下降 ($freshStopCount < 舊資料 50%)，已保留舊資料"
                    errors += "STOPS: $msg"
                    saveFailed(TransitDatasets.STOPS, plan.prevStopsState, syncStartAt, msg)
                }
            } else {
                savedStopCount = stopDao.countByOperator(operatorCode)
                if (remainingStopFailures.isNotEmpty() || remainingRouteFailures.isNotEmpty() || remainingRouteStopFailures.isNotEmpty()) {
                    val msg = if (remainingStopFailures.isNotEmpty()) {
                        "${remainingStopFailures.size} stop calls failed after retry; stale disable skipped${formatFailureDetails(remainingStopFailures)}"
                    } else {
                        "${remainingRouteFailures.size} route / ${remainingRouteStopFailures.size} route-stop calls failed after retry; stop stale disable skipped"
                    }
                    errors += "STOPS: $msg"
                    saveFailed(TransitDatasets.STOPS, plan.prevStopsState, syncStartAt, msg, rowCountOverride = savedStopCount)
                } else {
                    saveSuccess(TransitDatasets.STOPS, syncStartAt, plan.routesRemoteTs, null, savedStopCount)
                }
            }
        }

        val summary = "GMB: routes=$savedRouteCount, headways=$savedHeadwayCount, stops=$savedStopCount, routeStops=$savedRouteStopCount"
        return if (errors.isEmpty()) {
            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = true,
                summary = summary,
                recoveredByRetry = true
            )
        } else {
            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = summary,
                errorMessage = errors.joinToString("; ")
            )
        }
    }

    private fun meetsKeepThreshold(freshCount: Int, previousCount: Int): Boolean {
        return previousCount == 0 ||
            (freshCount > 0 && freshCount >= (previousCount * MIN_KEEP_RATIO).toInt())
    }

    private suspend fun fetchRouteDetail(
        region: String,
        routeCode: String,
        syncStartAt: Long,
        allRoutes: MutableList<TransitRouteEntity>,
        allHeadways: MutableList<TransitHeadwayTimetableEntity>,
        routeNoById: ConcurrentHashMap<String, String>,
        routeStopKeys: MutableSet<String>,
        limiterKey: String,
        maxConcurrency: Int,
        maxAttempts: Int,
        baseDelayMs: Long
    ): String? {
        return try {
            val response = rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = maxConcurrency,
                limiterKey = limiterKey,
                hostMaxConcurrency = MAX_CONCURRENCY,
                maxAttempts = maxAttempts,
                baseDelayMs = baseDelayMs,
                maxDelayMs = MAX_RETRY_DELAY_MS
            ) {
                apiService.getRouteDetail(region = region, routeCode = routeCode)
            }
            if (response.isSuccessful) {
                val variants = response.body()?.data.orEmpty()
                variants.forEach { variant ->
                    val (routes, headways) = variant.toEntities(
                        fallbackRegion = region,
                        fallbackRouteCode = routeCode,
                        syncStartAt = syncStartAt
                    )
                    if (routes.isNotEmpty()) {
                        allRoutes.addAll(routes)
                        routes.forEach { r ->
                            val rid = r.apiRouteId ?: r.serviceType
                            routeNoById[rid] = r.routeNo
                            routeStopKeys.add("$rid|${r.bound}")
                        }
                    }
                    if (headways.isNotEmpty()) {
                        allHeadways.addAll(headways)
                    }
                }
                null
            } else {
                response.code().toString()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.javaClass.simpleName
        }
    }

    private suspend fun fetchSingleRouteStopByKey(
        key: String,
        routeNoById: Map<String, String>,
        syncStartAt: Long,
        allRouteStops: MutableList<TransitRouteStopEntity>,
        uniqueStopIds: MutableSet<String>,
        stopNamesById: ConcurrentHashMap<String, Pair<String, String>>,
        limiterKey: String,
        maxConcurrency: Int,
        maxAttempts: Int,
        baseDelayMs: Long
    ): String? {
        val sep = key.indexOf('|')
        if (sep <= 0) return null
        val routeId = key.substring(0, sep)
        val routeSeq = key.substring(sep + 1).toIntOrNull() ?: return null
        val routeNo = routeNoById[routeId] ?: return null

        return try {
            val response = rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = maxConcurrency,
                limiterKey = limiterKey,
                hostMaxConcurrency = MAX_CONCURRENCY,
                maxAttempts = maxAttempts,
                baseDelayMs = baseDelayMs,
                maxDelayMs = MAX_RETRY_DELAY_MS
            ) {
                apiService.getRouteStops(routeId = routeId, routeSeq = routeSeq)
            }
            if (response.isSuccessful) {
                val data = response.body()?.data
                val dataTimestamp = data?.dataTimestamp
                val mapped = data?.routeStops.orEmpty().mapIndexedNotNull { index, item ->
                    val entity = item.toEntity(
                        routeNo = routeNo,
                        routeSeq = routeSeq,
                        routeId = routeId,
                        dataTimestamp = dataTimestamp,
                        fallbackSeq = index + 1,
                        syncStartAt = syncStartAt
                    ) ?: return@mapIndexedNotNull null
                    val tc = entity.stopNameOverrideTc.orEmpty()
                    val en = entity.stopNameOverrideEn.orEmpty()
                    if (tc.isNotEmpty() || en.isNotEmpty()) {
                        stopNamesById.putIfAbsent(entity.stopId, tc to en)
                    }
                    entity
                }
                if (mapped.isNotEmpty()) {
                    allRouteStops.addAll(mapped)
                    mapped.forEach { uniqueStopIds.add(it.stopId) }
                }
                null
            } else {
                response.code().toString()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.javaClass.simpleName
        }
    }

    private suspend fun fetchSingleStop(
        stopId: String,
        stopNamesById: Map<String, Pair<String, String>>,
        syncStartAt: Long,
        fetchedStops: MutableList<TransitStopEntity>,
        limiterKey: String,
        maxConcurrency: Int,
        maxAttempts: Int,
        baseDelayMs: Long
    ): String? {
        return try {
            val response = rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = maxConcurrency,
                limiterKey = limiterKey,
                hostMaxConcurrency = MAX_CONCURRENCY,
                maxAttempts = maxAttempts,
                baseDelayMs = baseDelayMs,
                maxDelayMs = MAX_RETRY_DELAY_MS
            ) {
                apiService.getStop(stopId)
            }
            if (response.isSuccessful) {
                val names = stopNamesById[stopId]
                val entity = response.body()?.data?.toEntity(
                    stopId = stopId,
                    fallbackNameTc = names?.first,
                    fallbackNameEn = names?.second,
                    syncStartAt = syncStartAt
                )
                if (entity != null) {
                    fetchedStops.add(entity)
                    null
                } else {
                    "empty"
                }
            } else {
                response.code().toString()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.javaClass.simpleName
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
        error: String,
        rowCountOverride: Int? = null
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
                rowCount = rowCountOverride ?: (previous?.rowCount ?: 0),
                lastError = error
            )
        )
    }
}
