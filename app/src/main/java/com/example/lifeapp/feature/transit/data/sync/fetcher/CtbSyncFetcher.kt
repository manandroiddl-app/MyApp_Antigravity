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
        private const val MAX_CONCURRENCY = 6
        private const val MAX_ATTEMPTS = 5
        private const val BASE_RETRY_DELAY_MS = 1_000L
        private const val MAX_RETRY_DELAY_MS = 15_000L
        private const val MIN_KEEP_RATIO = 0.5
        private const val CHUNK_SIZE = 500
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
        val failedRouteStopCalls = AtomicInteger(0)
        val processedRoutes = AtomicInteger(0)
        val totalRoutes = masterRoutes.size

        onProgress("CTB 序 0/$totalRoutes")
        coroutineScope {
            masterRoutes.map { masterRoute ->
                async {
                    val routeNo = masterRoute.route.trimmedOrNull() ?: return@async
                    val directions = listOf("O" to "outbound", "I" to "inbound")
                    for ((boundCode, apiDirection) in directions) {
                        try {
                            val response = rateLimitedExecutor.execute(
                                host = HOST,
                                maxConcurrency = MAX_CONCURRENCY,
                                maxAttempts = MAX_ATTEMPTS,
                                baseDelayMs = BASE_RETRY_DELAY_MS,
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
                            } else {
                                failedRouteStopCalls.incrementAndGet()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failedRouteStopCalls.incrementAndGet()
                        }
                    }

                    val done = processedRoutes.incrementAndGet()
                    if (done == 1 || done == totalRoutes || done % 10 == 0) {
                        onProgress("CTB 序 $done/$totalRoutes")
                    }
                }
            }.awaitAll()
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
        val failedStopCalls = AtomicInteger(0)
        val processedStops = AtomicInteger(0)
        val totalStopsToFetch = stopIdsToFetch.size

        if (totalStopsToFetch > 0) {
            onProgress("CTB 站 0/$totalStopsToFetch")
            coroutineScope {
                stopIdsToFetch.map { stopId ->
                    async {
                        try {
                            val response = rateLimitedExecutor.execute(
                                host = HOST,
                                maxConcurrency = MAX_CONCURRENCY,
                                maxAttempts = MAX_ATTEMPTS,
                                baseDelayMs = BASE_RETRY_DELAY_MS,
                                maxDelayMs = MAX_RETRY_DELAY_MS
                            ) {
                                apiService.getStop(stopId)
                            }
                            if (response.isSuccessful) {
                                response.body()?.data?.toEntity(syncStartAt)?.let {
                                    fetchedStops.add(it)
                                }
                            } else {
                                failedStopCalls.incrementAndGet()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failedStopCalls.incrementAndGet()
                        }

                        val done = processedStops.incrementAndGet()
                        if (done == 1 || done == totalStopsToFetch || done % 25 == 0) {
                            onProgress("CTB 站 $done/$totalStopsToFetch")
                        }
                    }
                }.awaitAll()
            }
        }

        val dedupedStops = fetchedStops.distinctBy { it.stopId }
        val routeStopFailures = failedRouteStopCalls.get()
        val stopFailures = failedStopCalls.get()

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
                val msg = "$routeStopFailures route-stop calls failed; stale prune skipped"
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
                    val msg = "$stopFailures stop calls failed; stale disable skipped"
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
