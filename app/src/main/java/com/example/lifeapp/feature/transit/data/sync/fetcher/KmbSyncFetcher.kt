package com.example.lifeapp.feature.transit.data.sync.fetcher

import android.util.Log
import androidx.room.withTransaction
import com.example.lifeapp.data.local.AppDatabase
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.example.lifeapp.feature.transit.data.local.entity.TransitSyncStateEntity
import com.example.lifeapp.feature.transit.data.remote.kmb.KmbApiService
import com.example.lifeapp.feature.transit.data.sync.OperatorSyncResult
import com.example.lifeapp.feature.transit.data.sync.PendingRetryPlan
import com.example.lifeapp.feature.transit.data.sync.SyncMode
import com.example.lifeapp.feature.transit.data.sync.TransitDatasets
import com.example.lifeapp.feature.transit.data.sync.TransitRetryPolicy
import com.example.lifeapp.feature.transit.data.sync.TransitSyncStatus
import com.example.lifeapp.feature.transit.data.sync.util.RateLimitedExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import retrofit2.Response
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

@Singleton
class KmbSyncFetcher internal constructor(
    private val apiService: KmbApiService,
    private val database: AppDatabase,
    private val routeDao: TransitRouteDao,
    private val stopDao: TransitStopDao,
    private val routeStopDao: TransitRouteStopDao,
    private val syncStateDao: TransitSyncStateDao,
    private val rateLimitedExecutor: RateLimitedExecutor,
    private val interDatasetDelayMs: Long,
    private val interDatasetJitterMs: Long,
    private val diagnosticLogger: (String) -> Unit
) : OperatorSyncFetcher {

    @Inject
    constructor(
        apiService: KmbApiService,
        database: AppDatabase,
        routeDao: TransitRouteDao,
        stopDao: TransitStopDao,
        routeStopDao: TransitRouteStopDao,
        syncStateDao: TransitSyncStateDao,
        rateLimitedExecutor: RateLimitedExecutor
    ) : this(
        apiService = apiService,
        database = database,
        routeDao = routeDao,
        stopDao = stopDao,
        routeStopDao = routeStopDao,
        syncStateDao = syncStateDao,
        rateLimitedExecutor = rateLimitedExecutor,
        interDatasetDelayMs = INTER_DATASET_DELAY_MS,
        interDatasetJitterMs = INTER_DATASET_JITTER_MS,
        diagnosticLogger = { msg -> Log.w(TAG, msg) }
    )

    override val operatorCode: String = "KMB"

    companion object {
        private const val TAG = "KmbSyncFetcher"
        private const val HOST = "data.etabus.gov.hk"
        private const val MIN_KEEP_RATIO = 0.5
        private const val CHUNK_SIZE = 500
        // Azure Front Door on data.etabus.gov.hk rate-limits rapid bursts with HTTP 403 (no Retry-After).
        private val KMB_RETRY_STATUS_CODES = RateLimitedExecutor.DEFAULT_RETRY_STATUS_CODES
        private const val INTER_DATASET_DELAY_MS = 5_000L
        private const val INTER_DATASET_JITTER_MS = 2_000L
        // Fail-fast retries with jitter avoid keeping the rolling 403 block window hot.
        private const val KMB_MAX_ATTEMPTS = 2
        private const val KMB_BASE_RETRY_DELAY_MS = 30_000L
        private const val KMB_MAX_RETRY_DELAY_MS = 45_000L
        private const val KMB_RETRY_JITTER_MS = 5_000L
        private const val KMB_FINAL_RETRY_ATTEMPTS = 2
        private const val KMB_FINAL_RETRY_BASE_DELAY_MS = 45_000L
        private const val KMB_FINAL_RETRY_MAX_DELAY_MS = 60_000L
        private const val KMB_FINAL_RETRY_JITTER_MS = 10_000L
        private const val MAX_ERROR_BODY_BYTES = 1024L
        private const val MAX_ERROR_BODY_SNIPPET = 200
        private val WHITESPACE_REGEX = Regex("\\s+")
        internal val DIAGNOSTIC_HEADERS = listOf(
            "x-azure-ref",
            "x-cache",
            "retry-after",
            "content-type",
            "server",
            "age"
        )

        internal fun formatHttpErrorDiagnostics(response: Response<*>): String {
            val code = response.code()
            val status = "HTTP $code ${response.message()}".trim()
            if (code != 403 && code != 429) return status

            val details = mutableListOf<String>()
            val headers = response.headers()
            for (name in DIAGNOSTIC_HEADERS) {
                val value = headers[name]?.trim()?.takeIf { it.isNotEmpty() }
                if (value != null) {
                    details += "$name=$value"
                }
            }

            val bodySnippet = try {
                response.errorBody()?.use { body ->
                    val source = body.source()
                    source.request(MAX_ERROR_BODY_BYTES)
                    source.buffer.clone().readUtf8()
                        .replace(WHITESPACE_REGEX, " ")
                        .trim()
                        .take(MAX_ERROR_BODY_SNIPPET)
                        .ifBlank { null }
                }
            } catch (_: Exception) {
                null
            }
            if (bodySnippet != null) {
                details += "body=\"$bodySnippet\""
            }

            return if (details.isEmpty()) status else "$status [${details.joinToString("; ")}]"
        }
    }

    private sealed interface FetchOutcome<out T> {
        data class Loaded<T>(
            val items: List<T>,
            val remoteTimestamp: String?,
            val etag: String?
        ) : FetchOutcome<T>

        data class NotModified(val previousState: TransitSyncStateEntity) : FetchOutcome<Nothing>
        data class Failed(
            val message: String,
            val persistedError: String = message,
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
            datasets = setOf(TransitDatasets.ROUTE_STOPS, TransitDatasets.STOPS, TransitDatasets.ROUTES),
            mode = mode,
            syncStartAt = syncStartAt,
            prevRoutesState = prevRoutesState,
            prevStopsState = prevStopsState,
            prevRouteStopsState = prevRouteStopsState,
            maxAttempts = KMB_MAX_ATTEMPTS,
            baseRetryDelayMs = KMB_BASE_RETRY_DELAY_MS,
            maxRetryDelayMs = KMB_MAX_RETRY_DELAY_MS,
            retryJitterMs = KMB_RETRY_JITTER_MS,
            isFinalRetry = false,
            onProgress = onProgress
        )
    }

    override suspend fun retryPending(
        plan: PendingRetryPlan,
        mode: SyncMode,
        onProgress: (String) -> Unit
    ): OperatorSyncResult? {
        if (plan !is PendingRetryPlan.Kmb || plan.failedDatasets.isEmpty()) return null
        return syncDatasets(
            datasets = plan.failedDatasets,
            mode = mode,
            syncStartAt = plan.syncStartAt,
            prevRoutesState = plan.prevRoutesState,
            prevStopsState = plan.prevStopsState,
            prevRouteStopsState = plan.prevRouteStopsState,
            maxAttempts = KMB_FINAL_RETRY_ATTEMPTS,
            baseRetryDelayMs = KMB_FINAL_RETRY_BASE_DELAY_MS,
            maxRetryDelayMs = KMB_FINAL_RETRY_MAX_DELAY_MS,
            retryJitterMs = KMB_FINAL_RETRY_JITTER_MS,
            isFinalRetry = true,
            onProgress = onProgress
        )
    }

    private suspend fun pauseBeforeNextDataset(hasPreviousRequest: Boolean) {
        if (!hasPreviousRequest) return
        val jitter = if (interDatasetJitterMs > 0L) {
            Random.nextLong(0L, interDatasetJitterMs + 1L)
        } else {
            0L
        }
        val waitMs = interDatasetDelayMs + jitter
        if (waitMs > 0L) {
            delay(waitMs)
        }
    }

    private suspend fun syncDatasets(
        datasets: Set<String>,
        mode: SyncMode,
        syncStartAt: Long,
        prevRoutesState: TransitSyncStateEntity?,
        prevStopsState: TransitSyncStateEntity?,
        prevRouteStopsState: TransitSyncStateEntity?,
        maxAttempts: Int,
        baseRetryDelayMs: Long,
        maxRetryDelayMs: Long,
        retryJitterMs: Long,
        isFinalRetry: Boolean,
        onProgress: (String) -> Unit
    ): OperatorSyncResult {
        val fetchRoutes = TransitDatasets.ROUTES in datasets
        val fetchStops = TransitDatasets.STOPS in datasets
        val fetchRouteStops = TransitDatasets.ROUTE_STOPS in datasets

        if (fetchRoutes) markSyncing(TransitDatasets.ROUTES, prevRoutesState, syncStartAt)
        if (fetchStops) markSyncing(TransitDatasets.STOPS, prevStopsState, syncStartAt)
        if (fetchRouteStops) markSyncing(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt)

        val prefix = if (isFinalRetry) "重試KMB" else "KMB"
        var hasMadeRequest = false

        // All network calls & JSON parsing happen OUTSIDE any DB write transaction so
        // existing Room rows stay 100% visible throughout the refresh.
        // Order: ROUTE_STOPS -> STOPS -> ROUTES with inter-dataset pacing so the heaviest
        // bulk endpoint runs first on a cold quota window.
        val routeStopsOutcome = if (fetchRouteStops) {
            hasMadeRequest = true
            onProgress("$prefix 站序")
            fetchDataset(
                label = "$prefix 站序",
                ifNoneMatch = if (mode == SyncMode.ONGOING_SYNC) prevRouteStopsState?.etag else null,
                previousState = prevRouteStopsState,
                maxAttempts = maxAttempts,
                baseRetryDelayMs = baseRetryDelayMs,
                maxRetryDelayMs = maxRetryDelayMs,
                retryJitterMs = retryJitterMs,
                onProgress = onProgress,
                call = { header -> apiService.getRouteStops(header) },
                transform = { body ->
                    val items = body.data.orEmpty()
                        .mapNotNull { it.toEntity(syncStartAt) }
                        .distinctBy { "${it.routeNo}|${it.bound}|${it.serviceType}|${it.seq}" }
                    items to body.generatedTimestamp?.trim()?.ifBlank { null }
                }
            )
        } else null

        val stopsOutcome = if (fetchStops) {
            pauseBeforeNextDataset(hasMadeRequest)
            hasMadeRequest = true
            onProgress("$prefix 車站")
            fetchDataset(
                label = "$prefix 車站",
                ifNoneMatch = if (mode == SyncMode.ONGOING_SYNC) prevStopsState?.etag else null,
                previousState = prevStopsState,
                maxAttempts = maxAttempts,
                baseRetryDelayMs = baseRetryDelayMs,
                maxRetryDelayMs = maxRetryDelayMs,
                retryJitterMs = retryJitterMs,
                onProgress = onProgress,
                call = { header -> apiService.getStops(header) },
                transform = { body ->
                    val items = body.data.orEmpty()
                        .mapNotNull { it.toEntity(syncStartAt) }
                        .distinctBy { it.stopId }
                    items to body.generatedTimestamp?.trim()?.ifBlank { null }
                }
            )
        } else null

        val routesOutcome = if (fetchRoutes) {
            pauseBeforeNextDataset(hasMadeRequest)
            onProgress("$prefix 路線")
            fetchDataset(
                label = "$prefix 路線",
                ifNoneMatch = if (mode == SyncMode.ONGOING_SYNC) prevRoutesState?.etag else null,
                previousState = prevRoutesState,
                maxAttempts = maxAttempts,
                baseRetryDelayMs = baseRetryDelayMs,
                maxRetryDelayMs = maxRetryDelayMs,
                retryJitterMs = retryJitterMs,
                onProgress = onProgress,
                call = { header -> apiService.getRoutes(header) },
                transform = { body ->
                    val items = body.data.orEmpty()
                        .mapNotNull { it.toEntity(syncStartAt) }
                        .distinctBy { it.routeKey }
                    items to body.generatedTimestamp?.trim()?.ifBlank { null }
                }
            )
        } else null

        onProgress("$prefix 寫入DB")
        val errors = mutableListOf<String>()
        val retryableFailedDatasets = linkedSetOf<String>()
        var routeCount = prevRoutesState?.rowCount ?: 0
        var stopCount = prevStopsState?.rowCount ?: 0
        var routeStopCount = prevRouteStopsState?.rowCount ?: 0

        // Single atomic transaction: readers under SQLite WAL mode see the complete old snapshot
        // until COMMIT, then switch seamlessly to the new snapshot.
        database.withTransaction {
            when (routesOutcome) {
                is FetchOutcome.Loaded -> {
                    val staleResult = routeDao.replaceOperatorRoutes(
                        operatorCode = operatorCode,
                        routes = routesOutcome.items,
                        cutoffSyncedAt = syncStartAt,
                        minKeepRatio = MIN_KEEP_RATIO,
                        chunkSize = CHUNK_SIZE
                    )
                    if (staleResult == -1) {
                        val msg = "路線數量異常下降 (${routesOutcome.items.size} < 舊資料 50%)，已保留舊資料"
                        errors += "ROUTES: $msg"
                        saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, msg)
                    } else {
                        routeCount = routesOutcome.items.size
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
                    saveSuccess(
                        dataset = TransitDatasets.ROUTES,
                        syncStartAt = syncStartAt,
                        remoteTimestamp = routesOutcome.previousState.remoteTimestamp,
                        etag = routesOutcome.previousState.etag,
                        rowCount = routesOutcome.previousState.rowCount
                    )
                }
                is FetchOutcome.Failed -> {
                    errors += "ROUTES: ${routesOutcome.message}"
                    if (routesOutcome.retryable) retryableFailedDatasets += TransitDatasets.ROUTES
                    saveFailed(TransitDatasets.ROUTES, prevRoutesState, syncStartAt, routesOutcome.persistedError)
                }
                null -> Unit
            }

            when (stopsOutcome) {
                is FetchOutcome.Loaded -> {
                    val staleResult = stopDao.replaceOperatorStops(
                        operatorCode = operatorCode,
                        stops = stopsOutcome.items,
                        cutoffSyncedAt = syncStartAt,
                        hardDeleteStale = false,
                        minKeepRatio = MIN_KEEP_RATIO,
                        chunkSize = CHUNK_SIZE
                    )
                    if (staleResult == -1) {
                        val msg = "車站數量異常下降 (${stopsOutcome.items.size} < 舊資料 50%)，已保留舊資料"
                        errors += "STOPS: $msg"
                        saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, msg)
                    } else {
                        stopCount = stopsOutcome.items.size
                        saveSuccess(
                            dataset = TransitDatasets.STOPS,
                            syncStartAt = syncStartAt,
                            remoteTimestamp = stopsOutcome.remoteTimestamp,
                            etag = stopsOutcome.etag,
                            rowCount = stopCount
                        )
                    }
                }
                is FetchOutcome.NotModified -> {
                    saveSuccess(
                        dataset = TransitDatasets.STOPS,
                        syncStartAt = syncStartAt,
                        remoteTimestamp = stopsOutcome.previousState.remoteTimestamp,
                        etag = stopsOutcome.previousState.etag,
                        rowCount = stopsOutcome.previousState.rowCount
                    )
                }
                is FetchOutcome.Failed -> {
                    errors += "STOPS: ${stopsOutcome.message}"
                    if (stopsOutcome.retryable) retryableFailedDatasets += TransitDatasets.STOPS
                    saveFailed(TransitDatasets.STOPS, prevStopsState, syncStartAt, stopsOutcome.persistedError)
                }
                null -> Unit
            }

            when (routeStopsOutcome) {
                is FetchOutcome.Loaded -> {
                    val staleResult = routeStopDao.replaceOperatorRouteStops(
                        operatorCode = operatorCode,
                        routeStops = routeStopsOutcome.items,
                        cutoffSyncedAt = syncStartAt,
                        minKeepRatio = MIN_KEEP_RATIO,
                        chunkSize = CHUNK_SIZE
                    )
                    if (staleResult == -1) {
                        val msg = "站序數量異常下降 (${routeStopsOutcome.items.size} < 舊資料 50%)，已保留舊資料"
                        errors += "ROUTE_STOPS: $msg"
                        saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, msg)
                    } else {
                        routeStopCount = routeStopsOutcome.items.size
                        saveSuccess(
                            dataset = TransitDatasets.ROUTE_STOPS,
                            syncStartAt = syncStartAt,
                            remoteTimestamp = routeStopsOutcome.remoteTimestamp,
                            etag = routeStopsOutcome.etag,
                            rowCount = routeStopCount
                        )
                    }
                }
                is FetchOutcome.NotModified -> {
                    saveSuccess(
                        dataset = TransitDatasets.ROUTE_STOPS,
                        syncStartAt = syncStartAt,
                        remoteTimestamp = routeStopsOutcome.previousState.remoteTimestamp,
                        etag = routeStopsOutcome.previousState.etag,
                        rowCount = routeStopsOutcome.previousState.rowCount
                    )
                }
                is FetchOutcome.Failed -> {
                    errors += "ROUTE_STOPS: ${routeStopsOutcome.message}"
                    if (routeStopsOutcome.retryable) retryableFailedDatasets += TransitDatasets.ROUTE_STOPS
                    saveFailed(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt, routeStopsOutcome.persistedError)
                }
                null -> Unit
            }
        }

        val summary = "KMB: routes=$routeCount, stops=$stopCount, routeStops=$routeStopCount"
        return if (errors.isEmpty()) {
            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = true,
                summary = summary,
                recoveredByRetry = isFinalRetry
            )
        } else {
            val retryPlan = if (!isFinalRetry && retryableFailedDatasets.isNotEmpty()) {
                PendingRetryPlan.Kmb(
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

    private suspend fun <B, T> fetchDataset(
        label: String,
        ifNoneMatch: String?,
        previousState: TransitSyncStateEntity?,
        maxAttempts: Int,
        baseRetryDelayMs: Long,
        maxRetryDelayMs: Long,
        retryJitterMs: Long,
        onProgress: (String) -> Unit,
        call: suspend (String?) -> Response<B>,
        transform: (B) -> Pair<List<T>, String?>
    ): FetchOutcome<T> {
        return try {
            val response = rateLimitedExecutor.execute(
                host = HOST,
                maxConcurrency = 1,
                maxAttempts = maxAttempts,
                baseDelayMs = baseRetryDelayMs,
                maxDelayMs = maxRetryDelayMs,
                retryStatusCodes = KMB_RETRY_STATUS_CODES,
                linearBackoff = true,
                jitterMaxMs = retryJitterMs,
                onRetry = { attempt, statusCode, waitMs ->
                    val seconds = waitMs / 1000L
                    val tag = if (statusCode == 403) "403" else if (statusCode > 0) "$statusCode" else "重試"
                    onProgress("$label $tag ${seconds}s $attempt/${(maxAttempts - 1).coerceAtLeast(1)}")
                }
            ) {
                call(ifNoneMatch)
            }
            when {
                response.code() == 304 && previousState != null -> {
                    FetchOutcome.NotModified(previousState)
                }
                response.isSuccessful -> {
                    val body = response.body()
                        ?: return FetchOutcome.Failed("回應內容為空", retryable = true)
                    val (items, remoteTimestamp) = transform(body)
                    val etag = response.headers()["ETag"]?.trim()?.ifBlank { null }
                    FetchOutcome.Loaded(items, remoteTimestamp, etag)
                }
                else -> {
                    val code = response.code()
                    val shortMsg = "HTTP $code ${response.message()}".trim()
                    val diagnostics = formatHttpErrorDiagnostics(response)
                    if (code == 403 || code == 429) {
                        diagnosticLogger("$label failed: $diagnostics")
                    }
                    FetchOutcome.Failed(
                        message = shortMsg,
                        persistedError = diagnostics,
                        retryable = TransitRetryPolicy.isRetryableHttpCode(code)
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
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
}
