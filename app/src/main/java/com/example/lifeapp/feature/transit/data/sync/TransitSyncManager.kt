package com.example.lifeapp.feature.transit.data.sync

import com.example.lifeapp.feature.transit.data.local.dao.TransitOperatorDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.example.lifeapp.feature.transit.data.sync.fetcher.CtbSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.GmbSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.HkkfSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.KmbSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.LrtSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.MtrSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.MtrbSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.NlbSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.OperatorSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.SunFerrySyncFetcher
import com.example.lifeapp.feature.transit.data.sync.util.TransitConnectivityChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Application-scoped transit catalog sync coordinator.
 *
 * Manual refreshes are dispatched through [TransitSyncScheduler] (`WorkManager` with a
 * `dataSync` Foreground Service notification) so Android does not freeze or drop sockets
 * when the user switches apps, and automatically retries if offline/killed (Option A).
 *
 * After all enabled operators complete Pass 1, any retryable failures trigger one
 * automatic sequential Pass 2 after a 60-second cool-down so shared hosts are quiet.
 */
@Singleton
class TransitSyncManager internal constructor(
    private val operatorDao: TransitOperatorDao,
    private val syncStateDao: TransitSyncStateDao,
    fetchers: List<OperatorSyncFetcher>,
    private val scheduler: TransitSyncScheduler,
    private val connectivityChecker: TransitConnectivityChecker,
    private val enabledOperatorsProvider: () -> List<String> = { TransitSyncConfig.enabledOperators },
    private val finalRetryCooldownMs: Long = FINAL_RETRY_COOLDOWN_MS,
    runStartupRecovery: Boolean = true
) {
    @Inject
    constructor(
        operatorDao: TransitOperatorDao,
        syncStateDao: TransitSyncStateDao,
        kmbSyncFetcher: KmbSyncFetcher,
        ctbSyncFetcher: CtbSyncFetcher,
        nlbSyncFetcher: NlbSyncFetcher,
        gmbSyncFetcher: GmbSyncFetcher,
        mtrbSyncFetcher: MtrbSyncFetcher,
        mtrSyncFetcher: MtrSyncFetcher,
        lrtSyncFetcher: LrtSyncFetcher,
        hkkfSyncFetcher: HkkfSyncFetcher,
        sunFerrySyncFetcher: SunFerrySyncFetcher,
        scheduler: TransitSyncScheduler,
        connectivityChecker: TransitConnectivityChecker
    ) : this(
        operatorDao = operatorDao,
        syncStateDao = syncStateDao,
        fetchers = listOf(
            kmbSyncFetcher,
            ctbSyncFetcher,
            nlbSyncFetcher,
            gmbSyncFetcher,
            mtrbSyncFetcher,
            mtrSyncFetcher,
            lrtSyncFetcher,
            hkkfSyncFetcher,
            sunFerrySyncFetcher
        ),
        scheduler = scheduler,
        connectivityChecker = connectivityChecker
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    @Volatile
    private var lastEnqueueAtMs: Long = 0L

    // Register additional operator fetchers here as cumulative rollout expands.
    private val allFetchers: Map<String, OperatorSyncFetcher> = fetchers.associateBy { it.operatorCode }

    private val _uiState = MutableStateFlow(TransitSyncUiState())
    val uiState: StateFlow<TransitSyncUiState> = _uiState.asStateFlow()

    init {
        if (runStartupRecovery) {
            scope.launch {
                val hasActiveWork = scheduler.hasActiveSyncWork()
                if (!hasActiveWork && !syncMutex.isLocked) {
                    syncStateDao.markStaleSyncingAsFailed(STALE_SYNCING_REASON)
                }
                refreshPersistedStatus()
            }
        }
    }

    internal suspend fun refreshPersistedStatus() {
        val enabledCodes = enabledOperatorsProvider()
        val latest = syncStateDao.getLatestSuccessTimestamp()
        val failed = loadOrderedFailedOperators(enabledCodes)
        _uiState.update { current ->
            current.copy(
                lastSuccessAt = current.lastSuccessAt ?: latest,
                failedOperators = if (current.isSyncing) current.failedOperators else failed
            )
        }
    }

    private suspend fun loadOrderedFailedOperators(enabledCodes: List<String>): List<String> {
        val failedSet = syncStateDao.getFailedOperatorCodes().toSet()
        return enabledCodes.filter { it in failedSet }
    }

    fun startFullRefresh() {
        lastEnqueueAtMs = System.currentTimeMillis()
        _uiState.update {
            if (it.isSyncing) it else it.copy(
                isSyncing = true,
                progressLabel = "準備同步...",
                completionMessage = null
            )
        }
        scheduler.enqueueManualSync(SyncMode.FULL_REFRESH)
    }

    fun onWorkStateInactiveIfIdle() {
        val recentlyEnqueued = System.currentTimeMillis() - lastEnqueueAtMs < ENQUEUE_GRACE_MS
        if (!syncMutex.isLocked && !recentlyEnqueued) {
            _uiState.update { current ->
                if (current.isSyncing) current.copy(isSyncing = false, progressLabel = null) else current
            }
        }
    }

    fun clearCompletionMessage() {
        _uiState.update { it.copy(completionMessage = null) }
    }

    suspend fun runSync(
        mode: SyncMode,
        onNotificationProgress: ((text: String, force: Boolean) -> Unit)? = null
    ): SyncRunOutcome = withContext(Dispatchers.IO) {
        if (!syncMutex.tryLock()) return@withContext SyncRunOutcome.ALREADY_RUNNING

        val syncStartAt = System.currentTimeMillis()
        val enabledCodes = enabledOperatorsProvider()
        val activeFetchers = enabledCodes.mapNotNull { allFetchers[it] }
        val total = activeFetchers.size

        try {
            if (!connectivityChecker.isOnline()) {
                val offlineMsg = "目前無網絡連線，恢復連線後將自動重試"
                _uiState.update {
                    it.copy(
                        isSyncing = false,
                        progressLabel = null,
                        completionMessage = offlineMsg
                    )
                }
                onNotificationProgress?.invoke(offlineMsg, true)
                return@withContext SyncRunOutcome.RETRYABLE_OFFLINE
            }

            val operatorStatuses = ConcurrentHashMap<String, String>()
            activeFetchers.forEach { operatorStatuses[it.operatorCode] = "…" }

            fun publishProgress(label: String, forceNotification: Boolean = false) {
                val snapshot = operatorStatuses.toMap()
                _uiState.update {
                    it.copy(
                        progressLabel = label,
                        operatorStatuses = snapshot
                    )
                }
                onNotificationProgress?.invoke(label, forceNotification)
            }

            val initialLabel = if (total > 0) "同步中 0/$total" else "同步中..."
            _uiState.update {
                it.copy(
                    isSyncing = true,
                    progressLabel = initialLabel,
                    completionMessage = null,
                    operatorStatuses = operatorStatuses.toMap()
                )
            }
            onNotificationProgress?.invoke(initialLabel, true)

            // Always ensure master operator metadata rows are seeded.
            operatorDao.upsertAll(
                TransitOperatorCatalog.seedOperators(
                    enabledOperators = enabledCodes.toSet(),
                    updatedAt = syncStartAt
                )
            )

            if (activeFetchers.isEmpty()) {
                _uiState.update {
                    it.copy(
                        isSyncing = false,
                        progressLabel = null,
                        completionMessage = "未啟用任何交通營辦商同步",
                        operatorStatuses = emptyMap()
                    )
                }
                return@withContext SyncRunOutcome.SUCCESS
            }

            // Pass 1: Run all enabled operators concurrently. Per-host concurrency limits and
            // shared cooldowns are enforced inside RateLimitedExecutor.
            val completedCount = AtomicInteger(0)
            val pass1Results = coroutineScope {
                activeFetchers.map { fetcher ->
                    async {
                        val result = try {
                            fetcher.sync(
                                mode = mode,
                                syncStartAt = syncStartAt,
                                onProgress = { detail ->
                                    operatorStatuses[fetcher.operatorCode] = detail
                                    val done = completedCount.get()
                                    val snapshot = formatCompactStatuses(enabledCodes, operatorStatuses)
                                    val label = "同步中 $done/$total $snapshot"
                                    _uiState.update {
                                        it.copy(
                                            progressLabel = label,
                                            operatorStatuses = operatorStatuses.toMap()
                                        )
                                    }
                                    onNotificationProgress?.invoke(label, false)
                                }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            OperatorSyncResult(
                                operatorCode = fetcher.operatorCode,
                                succeeded = false,
                                summary = "${fetcher.operatorCode}: failed",
                                errorMessage = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                            )
                        }
                        val done = completedCount.incrementAndGet()
                        operatorStatuses[fetcher.operatorCode] = when {
                            result.succeeded -> "✓"
                            result.hasRetryableFailures && result.retryPlan != null -> "待重試"
                            else -> "✗"
                        }
                        publishProgress(
                            label = "同步中 $done/$total ${formatCompactStatuses(enabledCodes, operatorStatuses)}",
                            forceNotification = true
                        )
                        result
                    }
                }.awaitAll()
            }

            // Merge Pass 1 results by operator code so Pass 2 can cleanly overwrite recovered ones.
            val finalResultsByOperator = pass1Results.associateBy { it.operatorCode }.toMutableMap()

            // Pass 2: One automatic sequential targeted retry after all operators finish Pass 1.
            val retryCandidates = pass1Results.filter { it.hasRetryableFailures && it.retryPlan != null }
            if (retryCandidates.isNotEmpty()) {
                if (!connectivityChecker.isOnline()) {
                    val latestSuccess = syncStateDao.getLatestSuccessTimestamp()
                    val msg = "部分資料待重試，但網絡已中斷；恢復連線後將自動重試"
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            progressLabel = null,
                            lastSuccessAt = latestSuccess ?: it.lastSuccessAt,
                            completionMessage = msg,
                            operatorStatuses = operatorStatuses.toMap()
                        )
                    }
                    onNotificationProgress?.invoke(msg, true)
                    return@withContext SyncRunOutcome.RETRYABLE_OFFLINE
                }

                val cooldownSeconds = (finalRetryCooldownMs / 1000L).coerceAtLeast(0L)
                publishProgress(
                    label = "冷卻重試中 ${cooldownSeconds}s (${retryCandidates.size}家)",
                    forceNotification = true
                )
                if (finalRetryCooldownMs > 0L) {
                    delay(finalRetryCooldownMs)
                }

                // Re-check connectivity right after cooldown before issuing Pass 2 calls.
                if (!connectivityChecker.isOnline()) {
                    val latestSuccess = syncStateDao.getLatestSuccessTimestamp()
                    val msg = "網絡已中斷，恢復連線後將自動重試失敗項目"
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            progressLabel = null,
                            lastSuccessAt = latestSuccess ?: it.lastSuccessAt,
                            completionMessage = msg,
                            operatorStatuses = operatorStatuses.toMap()
                        )
                    }
                    onNotificationProgress?.invoke(msg, true)
                    return@withContext SyncRunOutcome.RETRYABLE_OFFLINE
                }

                for (candidate in retryCandidates) {
                    val fetcher = allFetchers[candidate.operatorCode] ?: continue
                    val plan = candidate.retryPlan ?: continue
                    operatorStatuses[candidate.operatorCode] = "重試中"
                    publishProgress(
                        label = "最終重試 ${candidate.operatorCode}",
                        forceNotification = true
                    )

                    val retriedResult = try {
                        fetcher.retryPending(
                            plan = plan,
                            mode = mode,
                            onProgress = { detail ->
                                operatorStatuses[candidate.operatorCode] = detail
                                val label = "最終重試 $detail"
                                _uiState.update {
                                    it.copy(
                                        progressLabel = label,
                                        operatorStatuses = operatorStatuses.toMap()
                                    )
                                }
                                onNotificationProgress?.invoke(label, false)
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        OperatorSyncResult(
                            operatorCode = candidate.operatorCode,
                            succeeded = false,
                            summary = "${candidate.operatorCode}: retry failed",
                            errorMessage = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                        )
                    }

                    if (retriedResult != null) {
                        finalResultsByOperator[candidate.operatorCode] = retriedResult
                        operatorStatuses[candidate.operatorCode] = if (retriedResult.succeeded) "✓" else "✗"
                    }
                }
            }

            val finalResults = enabledCodes.mapNotNull { finalResultsByOperator[it] }
            val succeededCount = finalResults.count { it.succeeded }
            val recoveredCount = finalResults.count { it.succeeded && it.recoveredByRetry }
            val failedOperators = finalResults.filterNot { it.succeeded }.map { it.operatorCode }
            val failedCount = failedOperators.size
            val latestSuccess = syncStateDao.getLatestSuccessTimestamp()
            val message = when {
                failedCount == 0 && recoveredCount > 0 ->
                    "同步完成：成功 $succeededCount/$total（含最終重試恢復 $recoveredCount 家）"
                failedCount == 0 ->
                    "同步完成：成功 $succeededCount/$total"
                else -> {
                    val detail = finalResults.filterNot { it.succeeded }
                        .joinToString("；") { "${it.operatorCode}: ${it.errorMessage ?: "失敗"}" }
                    "同步完成：成功 $succeededCount/$total，失敗 $failedCount（$detail）"
                }
            }

            _uiState.update {
                it.copy(
                    isSyncing = false,
                    progressLabel = null,
                    lastSuccessAt = latestSuccess ?: it.lastSuccessAt,
                    completionMessage = message,
                    operatorStatuses = operatorStatuses.toMap(),
                    failedOperators = failedOperators
                )
            }
            return@withContext if (failedCount == 0) SyncRunOutcome.SUCCESS else SyncRunOutcome.PARTIAL_OR_FAILED
        } catch (e: CancellationException) {
            _uiState.update { it.copy(isSyncing = false, progressLabel = null) }
            throw e
        } catch (e: Exception) {
            val detail = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            _uiState.update {
                it.copy(
                    isSyncing = false,
                    progressLabel = null,
                    completionMessage = "同步失敗：$detail"
                )
            }
            return@withContext if (!connectivityChecker.isOnline()) {
                SyncRunOutcome.RETRYABLE_OFFLINE
            } else {
                SyncRunOutcome.PARTIAL_OR_FAILED
            }
        } finally {
            syncMutex.unlock()
        }
    }

    private fun formatCompactStatuses(
        enabledCodes: List<String>,
        statuses: Map<String, String>
    ): String {
        return enabledCodes.joinToString(" ") { code ->
            val st = statuses[code] ?: "…"
            "$code:$st"
        }
    }

    companion object {
        const val FINAL_RETRY_COOLDOWN_MS = 60_000L
        const val STALE_SYNCING_REASON = "上次同步未完成（應用程式可能曾被系統中止）"
        private const val ENQUEUE_GRACE_MS = 2_000L
    }
}
