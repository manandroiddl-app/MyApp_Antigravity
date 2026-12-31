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
import com.example.lifeapp.feature.transit.data.remote.nlb.NlbApiService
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
class NlbSyncFetcher @Inject constructor(
    private val apiService: NlbApiService,
    private val database: AppDatabase,
    private val routeDao: TransitRouteDao,
    private val stopDao: TransitStopDao,
    private val routeStopDao: TransitRouteStopDao,
    private val syncStateDao: TransitSyncStateDao,
    private val rateLimitedExecutor: RateLimitedExecutor
) : OperatorSyncFetcher {

    override val operatorCode: String = "NLB"

    companion object {
        private const val HOST = "rt.data.gov.hk"
        private const val MAIN_LIMITER_KEY = "NLB:main"
        private const val COOLDOWN_LIMITER_KEY = "NLB:cooldown"
        private const val FINAL_RETRY_LIMITER_KEY = "NLB:finalRetry"
        private const val MAX_CONCURRENCY = 3
        private const val COOLDOWN_RETRY_CONCURRENCY = 2
        private const val FINAL_RETRY_CONCURRENCY = 1
        // Shared ceiling across CTB + NLB on rt.data.gov.hk.
        private const val HOST_MAX_CONCURRENCY = 6
        private const val MAX_ATTEMPTS = 5
        private const val FINAL_RETRY_ATTEMPTS = 3
        private const val BASE_RETRY_DELAY_MS = 1_000L
        private const val FINAL_RETRY_BASE_DELAY_MS = 2_000L
        private const val MAX_RETRY_DELAY_MS = 15_000L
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
        val prevStopsState = syncStateDao.get(operatorCode, TransitDatasets.STOPS)
        val prevRouteStopsState = syncStateDao.get(operatorCode, TransitDatasets.ROUTE_STOPS)

        val prevStopCount = stopDao.countByOperator(operatorCode)
        val prevRouteStopCount = routeStopDao.countByOperator(operatorCode)

        markSyncing(TransitDatasets.ROUTES, prevRoutesState, syncStartAt)
        markSyncing(TransitDatasets.STOPS, prevStopsState, syncStartAt)
        markSyncing(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt)

        // All network calls & JSON parsing happen OUTSIDE any DB write transaction so
        // existing Room rows stay 100% visible throughout the refresh.
        onProgress("NLB 路線")
        val routeListResponse = try {
            rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = MAX_CONCURRENCY,
                limiterKey = MAIN_LIMITER_KEY,
                hostMaxConcurrency = HOST_MAX_CONCURRENCY,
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
            database.withTransaction {
                saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg)
                saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, "跳過：$msg")
                saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, "跳過：$msg")
            }
            return OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = "NLB: failed",
                errorMessage = msg,
                retryPlan = PendingRetryPlan.Nlb(
                    syncStartAt = syncStartAt,
                    fullRetry = true,
                    prevStopCount = prevStopCount,
                    prevRouteStopCount = prevRouteStopCount,
                    prevRoutesState = prevRoutesState,
                    prevStopsState = prevStopsState,
                    prevRouteStopsState = prevRouteStopsState
                ),
                hasRetryableFailures = true
            )
        }

        if (routeListResponse.code() == 304 && mode == SyncMode.ONGOING_SYNC && prevRoutesState != null) {
            database.withTransaction {
                saveSuccess(TransitDatasets.ROUTES, syncStartAt, prevRoutesState.remoteTimestamp, prevRoutesState.etag, prevRoutesState.rowCount)
                prevStopsState?.let {
                    saveSuccess(TransitDatasets.STOPS, syncStartAt, it.remoteTimestamp, it.etag, it.rowCount)
                }
                prevRouteStopsState?.let {
                    saveSuccess(TransitDatasets.ROUTE_STOPS, syncStartAt, it.remoteTimestamp, it.etag, it.rowCount)
                }
            }
            return OperatorSyncResult(operatorCode, succeeded = true, summary = "NLB: not modified (304)")
        }

        if (!routeListResponse.isSuccessful) {
            val code = routeListResponse.code()
            val retryable = TransitRetryPolicy.isRetryableHttpCode(code)
            val msg = "HTTP $code ${routeListResponse.message()}"
            database.withTransaction {
                saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg)
                saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, "跳過：$msg")
                saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, "跳過：$msg")
            }
            return OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = "NLB: failed",
                errorMessage = msg,
                retryPlan = if (retryable) {
                    PendingRetryPlan.Nlb(
                        syncStartAt = syncStartAt,
                        fullRetry = true,
                        prevStopCount = prevStopCount,
                        prevRouteStopCount = prevRouteStopCount,
                        prevRoutesState = prevRoutesState,
                        prevStopsState = prevStopsState,
                        prevRouteStopsState = prevRouteStopsState
                    )
                } else null,
                hasRetryableFailures = retryable
            )
        }

        val routesEtag = routeListResponse.headers()["ETag"].trimmedOrNull()
        val dedupedRoutes = routeListResponse.body()?.routes.orEmpty()
            .mapNotNull { it.toEntity(syncStartAt) }
            .distinctBy { it.routeKey }

        // Step 2: Fetch ordered stops (includes coordinates & section fares) for each routeId.
        val routeById = dedupedRoutes.mapNotNull { route ->
            route.apiRouteId?.let { it to route }
        }.toMap()
        val routeIds = routeById.keys.toList()
        val totalRoutes = routeIds.size
        val processedRoutes = AtomicInteger(0)

        val stopsById = ConcurrentHashMap<String, TransitStopEntity>()
        val allRouteStops = Collections.synchronizedList(mutableListOf<TransitRouteStopEntity>())
        val failedRouteIds = ConcurrentHashMap<String, String>()

        if (totalRoutes > 0) {
            onProgress("NLB 站 0/$totalRoutes")
            coroutineScope {
                routeIds.map { routeId ->
                    async {
                        val failure = fetchStopsForRouteId(
                            routeId = routeId,
                            routeById = routeById,
                            syncStartAt = syncStartAt,
                            stopsById = stopsById,
                            allRouteStops = allRouteStops,
                            limiterKey = MAIN_LIMITER_KEY,
                            maxConcurrency = MAX_CONCURRENCY,
                            maxAttempts = MAX_ATTEMPTS,
                            baseDelayMs = BASE_RETRY_DELAY_MS
                        )
                        if (failure != null) {
                            failedRouteIds[routeId] = failure
                        } else {
                            failedRouteIds.remove(routeId)
                        }

                        val done = processedRoutes.incrementAndGet()
                        if (done == 1 || done == totalRoutes || done % 10 == 0) {
                            onProgress("NLB 站 $done/$totalRoutes")
                        }
                    }
                }.awaitAll()
            }

            // Cool-down retry passes for any failed route-stop calls (3s -> 6s -> 9s).
            for ((passIndex, waitMs) in COOLDOWN_RETRY_DELAYS_MS.withIndex()) {
                val pending = failedRouteIds.keys.toList()
                if (pending.isEmpty()) break
                onProgress("NLB 站重試 ${passIndex + 1}/${COOLDOWN_RETRY_DELAYS_MS.size} (${pending.size}) ${waitMs / 1000L}s")
                delay(waitMs)
                coroutineScope {
                    pending.map { routeId ->
                        async {
                            val failure = fetchStopsForRouteId(
                                routeId = routeId,
                                routeById = routeById,
                                syncStartAt = syncStartAt,
                                stopsById = stopsById,
                                allRouteStops = allRouteStops,
                                limiterKey = COOLDOWN_LIMITER_KEY,
                                maxConcurrency = COOLDOWN_RETRY_CONCURRENCY,
                                maxAttempts = 2,
                                baseDelayMs = 1_500L
                            )
                            if (failure != null) {
                                failedRouteIds[routeId] = failure
                            } else {
                                failedRouteIds.remove(routeId)
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        val dedupedStops = stopsById.values.toList()
        val dedupedRouteStops = allRouteStops.distinctBy {
            "${it.routeNo}|${it.bound}|${it.serviceType}|${it.seq}"
        }
        val stopFailures = failedRouteIds.size

        // Single atomic transaction commit (WAL keeps old snapshot visible until COMMIT).
        onProgress("NLB 寫入DB")
        val errors = mutableListOf<String>()
        var savedRouteCount = prevRoutesState?.rowCount ?: 0
        var savedStopCount = prevStopsState?.rowCount ?: 0
        var savedRouteStopCount = prevRouteStopsState?.rowCount ?: 0

        database.withTransaction {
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
                saveSuccess(TransitDatasets.ROUTES, syncStartAt, null, routesEtag, savedRouteCount)
            }

            if (stopFailures == 0) {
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
                    saveSuccess(TransitDatasets.STOPS, syncStartAt, null, null, savedStopCount)
                }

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
                    saveSuccess(TransitDatasets.ROUTE_STOPS, syncStartAt, null, null, savedRouteStopCount)
                }
            } else {
                // Partial failure: upsert fetched rows without pruning stale data.
                if (dedupedStops.isNotEmpty()) {
                    dedupedStops.chunked(CHUNK_SIZE).forEach { stopDao.upsertAll(it) }
                }
                if (dedupedRouteStops.isNotEmpty()) {
                    dedupedRouteStops.chunked(CHUNK_SIZE).forEach { routeStopDao.upsertAll(it) }
                }
                savedStopCount = stopDao.countByOperator(operatorCode)
                savedRouteStopCount = routeStopDao.countByOperator(operatorCode)
                val msg = "$stopFailures stop-list calls failed; stale prune skipped${formatFailureDetails(failedRouteIds)}"
                errors += "STOPS/ROUTE_STOPS: $msg"
                saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, msg, rowCountOverride = savedStopCount)
                saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, msg, rowCountOverride = savedRouteStopCount)
            }
        }

        val summary = "NLB: routes=$savedRouteCount, stops=$savedStopCount, routeStops=$savedRouteStopCount"
        return if (errors.isEmpty()) {
            OperatorSyncResult(operatorCode, succeeded = true, summary = summary)
        } else {
            val retryableRoutes = failedRouteIds.filterValues(TransitRetryPolicy::isRetryableFailureToken)
            val nonRetryableRoutes = failedRouteIds.filterKeys { it !in retryableRoutes }
            val hasRetryable = retryableRoutes.isNotEmpty()

            val retryPlan = if (hasRetryable) {
                PendingRetryPlan.Nlb(
                    syncStartAt = syncStartAt,
                    fullRetry = false,
                    failedRouteIds = retryableRoutes.keys.toSet(),
                    nonRetryableRouteErrors = nonRetryableRoutes.toMap(),
                    routesById = routeById,
                    routesEtag = routesEtag,
                    prevStopCount = prevStopCount,
                    prevRouteStopCount = prevRouteStopCount,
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
                hasRetryableFailures = hasRetryable
            )
        }
    }

    override suspend fun retryPending(
        plan: PendingRetryPlan,
        mode: SyncMode,
        onProgress: (String) -> Unit
    ): OperatorSyncResult? {
        if (plan !is PendingRetryPlan.Nlb) return null
        if (plan.fullRetry) {
            val retried = sync(mode, plan.syncStartAt, onProgress)
            return retried.copy(recoveredByRetry = retried.succeeded)
        }

        val syncStartAt = plan.syncStartAt
        val stopsById = ConcurrentHashMap<String, TransitStopEntity>()
        val recoveredRouteStops = Collections.synchronizedList(mutableListOf<TransitRouteStopEntity>())
        val remainingFailures = ConcurrentHashMap<String, String>().apply {
            putAll(plan.nonRetryableRouteErrors)
        }

        val pendingRouteIds = plan.failedRouteIds.sorted()
        if (pendingRouteIds.isNotEmpty()) {
            onProgress("重試NLB 站 0/${pendingRouteIds.size}")
            pendingRouteIds.forEachIndexed { index, routeId ->
                val failure = fetchStopsForRouteId(
                    routeId = routeId,
                    routeById = plan.routesById,
                    syncStartAt = syncStartAt,
                    stopsById = stopsById,
                    allRouteStops = recoveredRouteStops,
                    limiterKey = FINAL_RETRY_LIMITER_KEY,
                    maxConcurrency = FINAL_RETRY_CONCURRENCY,
                    maxAttempts = FINAL_RETRY_ATTEMPTS,
                    baseDelayMs = FINAL_RETRY_BASE_DELAY_MS
                )
                if (failure != null) {
                    remainingFailures[routeId] = failure
                }
                val done = index + 1
                if (done == 1 || done == pendingRouteIds.size || done % 5 == 0) {
                    onProgress("重試NLB 站 $done/${pendingRouteIds.size}")
                }
            }
        }

        onProgress("重試NLB 寫入DB")
        val dedupedStops = stopsById.values.toList()
        val dedupedRouteStops = recoveredRouteStops.distinctBy {
            "${it.routeNo}|${it.bound}|${it.serviceType}|${it.seq}"
        }

        val errors = mutableListOf<String>()
        val savedRouteCount = routeDao.countByOperator(operatorCode)
        var savedStopCount = plan.prevStopCount
        var savedRouteStopCount = plan.prevRouteStopCount

        database.withTransaction {
            if (dedupedStops.isNotEmpty()) {
                dedupedStops.chunked(CHUNK_SIZE).forEach { stopDao.upsertAll(it) }
            }
            if (dedupedRouteStops.isNotEmpty()) {
                dedupedRouteStops.chunked(CHUNK_SIZE).forEach { routeStopDao.upsertAll(it) }
            }

            if (remainingFailures.isEmpty()) {
                val freshStopCount = stopDao.countSyncedSince(operatorCode, syncStartAt)
                if (meetsKeepThreshold(freshStopCount, plan.prevStopCount)) {
                    stopDao.setDisabledByStaleSync(operatorCode, syncStartAt)
                    savedStopCount = freshStopCount
                    saveSuccess(TransitDatasets.STOPS, syncStartAt, null, null, savedStopCount)
                } else {
                    val msg = "車站數量異常下降 ($freshStopCount < 舊資料 50%)，已保留舊資料"
                    errors += "STOPS: $msg"
                    saveFailed(TransitDatasets.STOPS, plan.prevStopsState, syncStartAt, msg)
                }

                val freshRouteStopCount = routeStopDao.countSyncedSince(operatorCode, syncStartAt)
                if (meetsKeepThreshold(freshRouteStopCount, plan.prevRouteStopCount)) {
                    routeStopDao.deleteStaleByOperator(operatorCode, syncStartAt)
                    savedRouteStopCount = freshRouteStopCount
                    saveSuccess(TransitDatasets.ROUTE_STOPS, syncStartAt, null, null, savedRouteStopCount)
                } else {
                    val msg = "站序數量異常下降 ($freshRouteStopCount < 舊資料 50%)，已保留舊資料"
                    errors += "ROUTE_STOPS: $msg"
                    saveFailed(TransitDatasets.ROUTE_STOPS, plan.prevRouteStopsState, syncStartAt, msg)
                }
            } else {
                savedStopCount = stopDao.countByOperator(operatorCode)
                savedRouteStopCount = routeStopDao.countByOperator(operatorCode)
                val msg = "${remainingFailures.size} stop-list calls failed after retry; stale prune skipped${formatFailureDetails(remainingFailures)}"
                errors += "STOPS/ROUTE_STOPS: $msg"
                saveFailed(TransitDatasets.STOPS, plan.prevStopsState, syncStartAt, msg, rowCountOverride = savedStopCount)
                saveFailed(TransitDatasets.ROUTE_STOPS, plan.prevRouteStopsState, syncStartAt, msg, rowCountOverride = savedRouteStopCount)
            }
        }

        val summary = "NLB: routes=$savedRouteCount, stops=$savedStopCount, routeStops=$savedRouteStopCount"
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

    private suspend fun fetchStopsForRouteId(
        routeId: String,
        routeById: Map<String, TransitRouteEntity>,
        syncStartAt: Long,
        stopsById: ConcurrentHashMap<String, TransitStopEntity>,
        allRouteStops: MutableList<TransitRouteStopEntity>,
        limiterKey: String,
        maxConcurrency: Int,
        maxAttempts: Int,
        baseDelayMs: Long
    ): String? {
        val route = routeById[routeId] ?: return null
        return try {
            val response = rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = maxConcurrency,
                limiterKey = limiterKey,
                hostMaxConcurrency = HOST_MAX_CONCURRENCY,
                maxAttempts = maxAttempts,
                baseDelayMs = baseDelayMs,
                maxDelayMs = MAX_RETRY_DELAY_MS
            ) {
                apiService.getStopsForRoute(routeId = routeId)
            }
            if (response.isSuccessful) {
                val rawStops = response.body()?.stops.orEmpty()
                val routeStops = mutableListOf<TransitRouteStopEntity>()
                rawStops.forEachIndexed { index, dto ->
                    dto.toStopEntity(syncStartAt)?.let { stop ->
                        stopsById.merge(stop.stopId, stop) { existing, incoming ->
                            // Prefer records that carry WGS84 coordinates.
                            if (existing.lat != null && existing.lng != null) existing else incoming
                        }
                    }
                    dto.toRouteStopEntity(
                        routeNo = route.routeNo,
                        routeId = routeId,
                        seq = index + 1,
                        syncStartAt = syncStartAt
                    )?.let { routeStops.add(it) }
                }
                if (routeStops.isNotEmpty()) {
                    allRouteStops.addAll(routeStops)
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
