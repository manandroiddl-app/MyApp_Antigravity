package com.example.lifeapp.feature.transit.data.sync

import com.example.lifeapp.feature.transit.data.local.dao.TransitOperatorDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.example.lifeapp.feature.transit.data.sync.fetcher.CtbSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.KmbSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.NlbSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.fetcher.OperatorSyncFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Application-scoped transit catalog sync coordinator.
 *
 * Runs on a dedicated [SupervisorJob] scope so navigating back to `HubScreen`
 * (e.g., to export the Room DB) never cancels an in-progress full refresh.
 */
@Singleton
class TransitSyncManager @Inject constructor(
    private val operatorDao: TransitOperatorDao,
    private val syncStateDao: TransitSyncStateDao,
    kmbSyncFetcher: KmbSyncFetcher,
    ctbSyncFetcher: CtbSyncFetcher,
    nlbSyncFetcher: NlbSyncFetcher
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    // Register additional operator fetchers here as cumulative rollout expands.
    private val allFetchers: Map<String, OperatorSyncFetcher> = listOf(
        kmbSyncFetcher,
        ctbSyncFetcher,
        nlbSyncFetcher
    ).associateBy { it.operatorCode }

    private val _uiState = MutableStateFlow(TransitSyncUiState())
    val uiState: StateFlow<TransitSyncUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            val latest = syncStateDao.getLatestSuccessTimestamp()
            if (latest != null) {
                _uiState.update { current ->
                    if (current.lastSuccessAt == null) current.copy(lastSuccessAt = latest) else current
                }
            }
        }
    }

    fun startFullRefresh() {
        scope.launch {
            runSync(SyncMode.FULL_REFRESH)
        }
    }

    fun clearCompletionMessage() {
        _uiState.update { it.copy(completionMessage = null) }
    }

    suspend fun runSync(mode: SyncMode): List<OperatorSyncResult> {
        if (!syncMutex.tryLock()) return emptyList()

        val syncStartAt = System.currentTimeMillis()
        val enabledCodes = TransitSyncConfig.enabledOperators
        val activeFetchers = enabledCodes.mapNotNull { allFetchers[it] }
        val total = activeFetchers.size

        try {
            _uiState.update {
                it.copy(
                    isSyncing = true,
                    progressLabel = if (total > 0) "同步中 0/$total" else "同步中...",
                    completionMessage = null
                )
            }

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
                        completionMessage = "未啟用任何交通營辦商同步"
                    )
                }
                return emptyList()
            }

            // Run all enabled operators concurrently. Per-host concurrency limits are enforced
            // inside RateLimitedExecutor so distinct hosts run in parallel without overloading shared hosts.
            val completedCount = AtomicInteger(0)
            val results = coroutineScope {
                activeFetchers.map { fetcher ->
                    async {
                        val result = try {
                            fetcher.sync(
                                mode = mode,
                                syncStartAt = syncStartAt,
                                onProgress = { detail ->
                                    val done = completedCount.get()
                                    _uiState.update {
                                        it.copy(progressLabel = "同步中 $done/$total ($detail)")
                                    }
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
                        _uiState.update {
                            it.copy(progressLabel = "同步中 $done/$total (${fetcher.operatorCode}完成)")
                        }
                        result
                    }
                }.awaitAll()
            }

            val succeededCount = results.count { it.succeeded }
            val failedCount = results.size - succeededCount
            val latestSuccess = syncStateDao.getLatestSuccessTimestamp()
            val message = if (failedCount == 0) {
                "同步完成：成功 $succeededCount/$total"
            } else {
                val detail = results.filterNot { it.succeeded }
                    .joinToString("；") { "${it.operatorCode}: ${it.errorMessage ?: "失敗"}" }
                "同步完成：成功 $succeededCount/$total，失敗 $failedCount（$detail）"
            }

            _uiState.update {
                it.copy(
                    isSyncing = false,
                    progressLabel = null,
                    lastSuccessAt = latestSuccess ?: it.lastSuccessAt,
                    completionMessage = message
                )
            }
            return results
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
            return emptyList()
        } finally {
            syncMutex.unlock()
        }
    }
}
