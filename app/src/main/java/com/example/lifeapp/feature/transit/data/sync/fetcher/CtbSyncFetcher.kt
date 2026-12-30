package com.example.lifeapp.feature.transit.data.sync.fetcher

import androidx.room.withTransaction
import com.example.lifeapp.data.local.AppDatabase
import com.example.lifeapp.feature.transit.data.local.dao.TransitOperatorDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitSyncStateEntity
import com.example.lifeapp.feature.transit.data.remote.ctb.CtbApiService
import com.example.lifeapp.feature.transit.data.sync.OperatorSyncResult
import com.example.lifeapp.feature.transit.data.sync.SyncMode
import com.example.lifeapp.feature.transit.data.sync.TransitDatasets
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
class CtbSyncFetcher @Inject constructor(
    private val apiService: CtbApiService,
    private val database: AppDatabase,
    private val operatorDao: TransitOperatorDao,
    private val routeDao: TransitRouteDao,
    private val stopDao: TransitStopDao,
    private val routeStopDao: TransitRouteStopDao,
    private val syncStateDao: TransitSyncStateDao,
    private val rateLimitedExecutor: RateLimitedExecutor
) : OperatorSyncFetcher {

    override val operatorCode: String = "CTB"

    companion object {
        private const val HOST = "rt.data.gov.hk"
        private const val MAIN_LIMITER_KEY = "CTB:main"
        private const val COOLDOWN_LIMITER_KEY = "CTB:cooldown"
        private const val MAX_CONCURRENCY = 6
        private const val COOLDOWN_RETRY_CONCURRENCY = 2
        private const val MAX_ATTEMPTS = 5
        private const val BASE_RETRY_DELAY_MS = 1_000L
        private const val MAX_RETRY_DELAY_MS = 15_000L
        // Cool-down retry passes after the main burst: 3s -> 6s -> 9s.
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

        markSyncing(TransitDatasets.ROUTES, prevRoutesState, syncStartAt)
        markSyncing(TransitDatasets.STOPS, prevStopsState, syncStartAt)
        markSyncing(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt)

        // All network calls & JSON parsing happen OUTSIDE any DB write transaction so
        // existing Room rows stay 100% visible throughout the refresh.
        onProgress("CTB 公司")
        val companyUrl = try {
            val response = rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = MAX_CONCURRENCY,
                limiterKey = MAIN_LIMITER_KEY,
                hostMaxConcurrency = MAX_CONCURRENCY,
                maxAttempts = 3,
                baseDelayMs = BASE_RETRY_DELAY_MS
            ) {
                apiService.getCompany("CTB")
            }
            if (response.isSuccessful) response.body()?.data?.url.trimmedOrNull() else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        onProgress("CTB 路線")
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
                apiService.getRoutes(
                    companyId = "CTB",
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
            return OperatorSyncResult(operatorCode, succeeded = false, summary = "CTB: failed", errorMessage = msg)
        }

        if (routeListResponse.code() == 304 && mode == SyncMode.ONGOING_SYNC && prevRoutesState != null) {
            database.withTransaction {
                saveSuccess(TransitDatasets.ROUTES, syncStartAt, prevRoutesState.remoteTimestamp, prevRoutesState.etag, prevRoutesState.rowCount)
                prevRouteStopsState?.let {
                    saveSuccess(TransitDatasets.ROUTE_STOPS, syncStartAt, it.remoteTimestamp, it.etag, it.rowCount)
                }
                prevStopsState?.let {
                    saveSuccess(TransitDatasets.STOPS, syncStartAt, it.remoteTimestamp, it.etag, it.rowCount)
                }
                if (companyUrl != null) {
                    operatorDao.updateWebsiteUrl(operatorCode, companyUrl, syncStartAt)
                }
            }
            return OperatorSyncResult(operatorCode, succeeded = true, summary = "CTB: not modified (304)")
        }

        if (!routeListResponse.isSuccessful) {
            val msg = "HTTP ${routeListResponse.code()} ${routeListResponse.message()}"
            database.withTransaction {
                saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg)
                saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, "跳過：$msg")
                saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, "跳過：$msg")
            }
            return OperatorSyncResult(operatorCode, succeeded = false, summary = "CTB: failed", errorMessage = msg)
        }

        val routeListBody = routeListResponse.body()
        val masterRoutes = routeListBody?.data.orEmpty()
            .filter { !it.route.trimmedOrNull().isNullOrEmpty() }
            .distinctBy { it.route.trimmedOrNull() }
        val routesRemoteTs = routeListBody?.generatedTimestamp.trimmedOrNull()
        val routesEtag = routeListResponse.headers()["ETag"].trimmedOrNull()

        // Step 2: Fetch route-stops for both outbound and inbound per route (no bulk endpoint in CTB v2).
        val directionalRoutes = Collections.synchronizedList(mutableListOf<TransitRouteEntity>())
        val allRouteStops = Collections.synchronizedList(mutableListOf<TransitRouteStopEntity>())
        val uniqueStopIds = ConcurrentHashMap.newKeySet<String>()
        val failedRouteStops = ConcurrentHashMap<String, String>()
        val masterRouteByNo = masterRoutes.mapNotNull { r ->
            r.route.trimmedOrNull()?.let { it to r }
        }.toMap()
        val processedRoutes = AtomicInteger(0)
        val totalRoutes = masterRoutes.size

        suspend fun fetchSingleRouteStop(
            routeNo: String,
            boundCode: String,
            apiDirection: String,
            limiterKey: String,
            maxConcurrency: Int,
            maxAttempts: Int,
            baseDelayMs: Long
        ): String? {
            val masterRoute = masterRouteByNo[routeNo] ?: return null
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
                    apiService.getRouteStops("CTB", routeNo, apiDirection)
                }
                if (response.isSuccessful) {
                    val rawStops = response.body()?.data.orEmpty()
                    val mapped = rawStops.mapNotNull {
                        it.toEntity(
                            fallbackRouteNo = routeNo,
                            fallbackBound = boundCode,
                            syncStartAt = syncStartAt
                        )
                    }
                    if (mapped.isNotEmpty()) {
                        masterRoute.toEntity(boundCode, syncStartAt)?.let {
                            directionalRoutes.add(it)
                        }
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

        onProgress("CTB 序 0/$totalRoutes")
        coroutineScope {
            masterRoutes.map { masterRoute ->
                async {
                    val routeNo = masterRoute.route.trimmedOrNull() ?: return@async
                    val directions = listOf("O" to "outbound", "I" to "inbound")
                    for ((boundCode, apiDirection) in directions) {
                        val failure = fetchSingleRouteStop(
                            routeNo = routeNo,
                            boundCode = boundCode,
                            apiDirection = apiDirection,
                            limiterKey = MAIN_LIMITER_KEY,
                            maxConcurrency = MAX_CONCURRENCY,
                            maxAttempts = MAX_ATTEMPTS,
                            baseDelayMs = BASE_RETRY_DELAY_MS
                        )
                        val key = "$routeNo-$boundCode"
                        if (failure != null) {
                            failedRouteStops[key] = failure
                        } else {
                            failedRouteStops.remove(key)
                        }
                    }

                    val done = processedRoutes.incrementAndGet()
                    if (done == 1 || done == totalRoutes || done % 10 == 0) {
                        onProgress("CTB 序 $done/$totalRoutes")
                    }
                }
            }.awaitAll()
        }

        // Cool-down retry passes for any failed route-stop calls (3s -> 6s -> 9s).
        for ((passIndex, waitMs) in COOLDOWN_RETRY_DELAYS_MS.withIndex()) {
            val pending = failedRouteStops.keys.toList()
            if (pending.isEmpty()) break
            onProgress("CTB 序重試 ${passIndex + 1}/${COOLDOWN_RETRY_DELAYS_MS.size} (${pending.size}) ${waitMs / 1000L}s")
            delay(waitMs)
            coroutineScope {
                pending.map { key ->
                    async {
                        val dashIndex = key.lastIndexOf('-')
                        if (dashIndex <= 0) {
                            failedRouteStops.remove(key)
                            return@async
                        }
                        val routeNo = key.substring(0, dashIndex)
                        val boundCode = key.substring(dashIndex + 1)
                        val apiDirection = if (boundCode == "O") "outbound" else "inbound"
                        val failure = fetchSingleRouteStop(
                            routeNo = routeNo,
                            boundCode = boundCode,
                            apiDirection = apiDirection,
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

        val dedupedRoutes = directionalRoutes.distinctBy { it.routeKey }
        val dedupedRouteStops = allRouteStops.distinctBy { "${it.routeNo}|${it.bound}|${it.serviceType}|${it.seq}" }

        // Step 3: Fetch stop metadata (no bulk endpoint in CTB v2).
        // On ONGOING_SYNC, skip stop_ids already stored in transit_stop.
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

        suspend fun fetchSingleStop(
            stopId: String,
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
                    val entity = response.body()?.data?.toEntity(syncStartAt)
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

        if (totalStopsToFetch > 0) {
            onProgress("CTB 站 0/$totalStopsToFetch")
            coroutineScope {
                stopIdsToFetch.map { stopId ->
                    async {
                        val failure = fetchSingleStop(
                            stopId = stopId,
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
                        if (done == 1 || done == totalStopsToFetch || done % 25 == 0) {
                            onProgress("CTB 站 $done/$totalStopsToFetch")
                        }
                    }
                }.awaitAll()
            }

            // Cool-down retry passes for any failed stop calls (3s -> 6s -> 9s).
            for ((passIndex, waitMs) in COOLDOWN_RETRY_DELAYS_MS.withIndex()) {
                val pending = failedStops.keys.toList()
                if (pending.isEmpty()) break
                onProgress("CTB 站重試 ${passIndex + 1}/${COOLDOWN_RETRY_DELAYS_MS.size} (${pending.size}) ${waitMs / 1000L}s")
                delay(waitMs)
                coroutineScope {
                    pending.map { stopId ->
                        async {
                            val failure = fetchSingleStop(
                                stopId = stopId,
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
        val routeStopFailures = failedRouteStops.size
        val stopFailures = failedStops.size

        // Step 4: Single atomic transaction commit (WAL keeps old snapshot visible until COMMIT).
        onProgress("CTB 寫入DB")
        val errors = mutableListOf<String>()
        var savedRouteCount = prevRoutesState?.rowCount ?: 0
        var savedRouteStopCount = prevRouteStopsState?.rowCount ?: 0
        var savedStopCount = prevStopsState?.rowCount ?: 0

        database.withTransaction {
            if (companyUrl != null) {
                operatorDao.updateWebsiteUrl(operatorCode, companyUrl, syncStartAt)
            }

            if (routeStopFailures == 0) {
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
                // Partial failure: upsert fetched rows without pruning stale data.
                dedupedRoutes.chunked(CHUNK_SIZE).forEach { routeDao.upsertAll(it) }
                dedupedRouteStops.chunked(CHUNK_SIZE).forEach { routeStopDao.upsertAll(it) }
                savedRouteCount = routeDao.countByOperator(operatorCode)
                savedRouteStopCount = routeStopDao.countByOperator(operatorCode)
                val msg = "$routeStopFailures route-stop calls failed; stale prune skipped${formatFailureDetails(failedRouteStops)}"
                errors += "ROUTE_STOPS: $msg"
                saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg, rowCountOverride = savedRouteCount)
                saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, msg, rowCountOverride = savedRouteStopCount)
            }

            if (mode == SyncMode.FULL_REFRESH && stopFailures == 0 && routeStopFailures == 0) {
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
                if (stopFailures > 0) {
                    val msg = "$stopFailures stop calls failed; stale disable skipped${formatFailureDetails(failedStops)}"
                    errors += "STOPS: $msg"
                    saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, msg, rowCountOverride = savedStopCount)
                } else {
                    saveSuccess(TransitDatasets.STOPS, syncStartAt, routesRemoteTs, null, savedStopCount)
                }
            }
        }

        val summary = "CTB: routes=$savedRouteCount, stops=$savedStopCount, routeStops=$savedRouteStopCount"
        return if (errors.isEmpty()) {
            OperatorSyncResult(operatorCode, succeeded = true, summary = summary)
        } else {
            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = summary,
                errorMessage = errors.joinToString("; ")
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
