package com.example.lifeapp.feature.transit.data.sync

import android.content.ContextWrapper
import androidx.work.WorkInfo
import com.example.lifeapp.feature.transit.data.local.dao.TransitOperatorDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.example.lifeapp.feature.transit.data.local.entity.TransitOperatorEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitSyncStateEntity
import com.example.lifeapp.feature.transit.data.sync.fetcher.OperatorSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.util.TransitConnectivityChecker
import com.example.lifeapp.feature.transit.ui.MULTIPLE_FAILURES_LABEL
import com.example.lifeapp.feature.transit.ui.formatFailureTrailingInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitSyncManagerRetryTest {

    private class FakeOperatorDao : TransitOperatorDao {
        val operators = mutableListOf<TransitOperatorEntity>()
        override fun observeAll(): Flow<List<TransitOperatorEntity>> = MutableStateFlow(operators)
        override fun observeEnabled(): Flow<List<TransitOperatorEntity>> = MutableStateFlow(operators.filter { it.enabled })
        override suspend fun getByCode(operatorCode: String): TransitOperatorEntity? = operators.find { it.operatorCode == operatorCode }
        override suspend fun upsertAll(operators: List<TransitOperatorEntity>) {
            this.operators.clear()
            this.operators.addAll(operators)
        }
        override suspend fun updateWebsiteUrl(operatorCode: String, websiteUrl: String?, updatedAt: Long) = Unit
    }

    private class FakeSyncStateDao : TransitSyncStateDao {
        val states = mutableMapOf<Pair<String, String>, TransitSyncStateEntity>()
        override fun observeAll(): Flow<List<TransitSyncStateEntity>> = MutableStateFlow(states.values.toList())
        override suspend fun get(operatorCode: String, dataset: String): TransitSyncStateEntity? = states[operatorCode to dataset]
        override suspend fun getByOperator(operatorCode: String): List<TransitSyncStateEntity> =
            states.values.filter { it.operatorCode == operatorCode }
        override suspend fun upsert(state: TransitSyncStateEntity) {
            states[state.operatorCode to state.dataset] = state
        }
        override suspend fun upsertAll(states: List<TransitSyncStateEntity>) {
            states.forEach { upsert(it) }
        }
        override suspend fun getLatestSuccessTimestamp(): Long? =
            states.values.filter { it.status == TransitSyncStatus.SUCCESS }.mapNotNull { it.lastSuccessAt }.maxOrNull()
        override suspend fun getFailedOperatorCodes(): List<String> =
            states.values.filter { it.status == TransitSyncStatus.FAILED }.map { it.operatorCode }.distinct()
        override suspend fun markStaleSyncingAsFailed(reason: String): Int {
            var count = 0
            states.keys.toList().forEach { key ->
                val cur = states[key] ?: return@forEach
                if (cur.status == TransitSyncStatus.SYNCING) {
                    states[key] = cur.copy(
                        status = TransitSyncStatus.FAILED,
                        lastError = cur.lastError?.takeIf { it.isNotBlank() } ?: reason
                    )
                    count++
                }
            }
            return count
        }
    }

    private class FakeScheduler : TransitSyncScheduler(object : ContextWrapper(null) {}) {
        var enqueuedCount = 0
        override fun enqueueManualSync(mode: SyncMode) {
            enqueuedCount++
        }
        override fun observeManualSyncWorkInfo(): Flow<List<WorkInfo>> = emptyFlow()
        override suspend fun hasActiveSyncWork(): Boolean = false
    }

    private class FakeConnectivityChecker(var online: Boolean) : TransitConnectivityChecker(object : ContextWrapper(null) {}) {
        override fun isOnline(): Boolean = online
    }

    private class ScriptedFetcher(
        override val operatorCode: String,
        private val events: MutableList<String>,
        private val onSync: suspend (Long) -> OperatorSyncResult,
        private val onRetry: suspend (PendingRetryPlan) -> OperatorSyncResult? = { null }
    ) : OperatorSyncFetcher {
        var syncCalls = 0
        var retryCalls = 0
        override suspend fun sync(mode: SyncMode, syncStartAt: Long, onProgress: (String) -> Unit): OperatorSyncResult {
            syncCalls++
            events += "pass1:$operatorCode"
            return onSync(syncStartAt)
        }
        override suspend fun retryPending(plan: PendingRetryPlan, mode: SyncMode, onProgress: (String) -> Unit): OperatorSyncResult? {
            retryCalls++
            events += "pass2:$operatorCode"
            return onRetry(plan)
        }
    }

    @Test
    fun `pass 2 runs sequentially only after all operators complete pass 1 and only for retryable failures`() = runBlocking {
        val events = mutableListOf<String>()
        val kmb = ScriptedFetcher(
            operatorCode = "KMB",
            events = events,
            onSync = { ts ->
                OperatorSyncResult(
                    operatorCode = "KMB",
                    succeeded = false,
                    summary = "KMB failed",
                    errorMessage = "HTTP 403",
                    retryPlan = PendingRetryPlan.Kmb(
                        syncStartAt = ts,
                        failedDatasets = setOf(TransitDatasets.ROUTE_STOPS),
                        prevRoutesState = null,
                        prevStopsState = null,
                        prevRouteStopsState = null
                    ),
                    hasRetryableFailures = true
                )
            },
            onRetry = {
                OperatorSyncResult("KMB", succeeded = true, summary = "KMB recovered", recoveredByRetry = true)
            }
        )
        val ctb = ScriptedFetcher(
            operatorCode = "CTB",
            events = events,
            onSync = {
                OperatorSyncResult("CTB", succeeded = true, summary = "CTB ok")
            }
        )
        val nlb = ScriptedFetcher(
            operatorCode = "NLB",
            events = events,
            onSync = { ts ->
                OperatorSyncResult(
                    operatorCode = "NLB",
                    succeeded = false,
                    summary = "NLB failed",
                    errorMessage = "HTTP 429",
                    retryPlan = PendingRetryPlan.Nlb(
                        syncStartAt = ts,
                        fullRetry = false,
                        failedRouteIds = setOf("1")
                    ),
                    hasRetryableFailures = true
                )
            },
            onRetry = {
                OperatorSyncResult("NLB", succeeded = true, summary = "NLB recovered", recoveredByRetry = true)
            }
        )

        val manager = TransitSyncManager(
            operatorDao = FakeOperatorDao(),
            syncStateDao = FakeSyncStateDao(),
            fetchers = listOf(kmb, ctb, nlb),
            scheduler = FakeScheduler(),
            connectivityChecker = FakeConnectivityChecker(online = true),
            enabledOperatorsProvider = { listOf("KMB", "CTB", "NLB") },
            finalRetryCooldownMs = 0L,
            runStartupRecovery = false
        )

        val outcome = manager.runSync(SyncMode.FULL_REFRESH)

        assertEquals(SyncRunOutcome.SUCCESS, outcome)
        assertEquals(1, kmb.retryCalls)
        assertEquals(0, ctb.retryCalls)
        assertEquals(1, nlb.retryCalls)
        assertEquals(3, events.take(3).count { it.startsWith("pass1:") })
        assertEquals(listOf("pass2:KMB", "pass2:NLB"), events.drop(3))
        assertTrue(manager.uiState.value.completionMessage.orEmpty().contains("成功 3/3"))
        assertTrue(manager.uiState.value.failedOperators.isEmpty())
    }

    @Test
    fun `non-retryable failure skips pass 2 and returns partial_or_failed`() = runBlocking {
        val events = mutableListOf<String>()
        val kmb = ScriptedFetcher(
            operatorCode = "KMB",
            events = events,
            onSync = {
                OperatorSyncResult(
                    operatorCode = "KMB",
                    succeeded = false,
                    summary = "KMB 404",
                    errorMessage = "HTTP 404 Not Found",
                    retryPlan = null,
                    hasRetryableFailures = false
                )
            }
        )

        val manager = TransitSyncManager(
            operatorDao = FakeOperatorDao(),
            syncStateDao = FakeSyncStateDao(),
            fetchers = listOf(kmb),
            scheduler = FakeScheduler(),
            connectivityChecker = FakeConnectivityChecker(online = true),
            enabledOperatorsProvider = { listOf("KMB") },
            finalRetryCooldownMs = 0L,
            runStartupRecovery = false
        )

        val outcome = manager.runSync(SyncMode.FULL_REFRESH)

        assertEquals(SyncRunOutcome.PARTIAL_OR_FAILED, outcome)
        assertEquals(0, kmb.retryCalls)
        assertEquals(listOf("KMB"), manager.uiState.value.failedOperators)
    }

    @Test
    fun `offline check returns retryable_offline without running fetchers`() = runBlocking {
        val events = mutableListOf<String>()
        val kmb = ScriptedFetcher(
            operatorCode = "KMB",
            events = events,
            onSync = { OperatorSyncResult("KMB", succeeded = true, summary = "ok") }
        )

        val manager = TransitSyncManager(
            operatorDao = FakeOperatorDao(),
            syncStateDao = FakeSyncStateDao(),
            fetchers = listOf(kmb),
            scheduler = FakeScheduler(),
            connectivityChecker = FakeConnectivityChecker(online = false),
            enabledOperatorsProvider = { listOf("KMB") },
            finalRetryCooldownMs = 0L,
            runStartupRecovery = false
        )

        val outcome = manager.runSync(SyncMode.FULL_REFRESH)

        assertEquals(SyncRunOutcome.RETRYABLE_OFFLINE, outcome)
        assertEquals(0, kmb.syncCalls)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `retry policy treats 403 429 5xx and exception tokens as retryable and 404 as non-retryable`() {
        assertTrue(TransitRetryPolicy.isRetryableFailureToken("403"))
        assertTrue(TransitRetryPolicy.isRetryableFailureToken("429"))
        assertTrue(TransitRetryPolicy.isRetryableFailureToken("503"))
        assertTrue(TransitRetryPolicy.isRetryableFailureToken("SocketTimeoutException"))
        assertTrue(TransitRetryPolicy.isRetryableFailureToken("empty"))
        assertEquals(false, TransitRetryPolicy.isRetryableFailureToken("404"))
        assertEquals(false, TransitRetryPolicy.isRetryableFailureToken("400"))
    }

    @Test
    fun `stale syncing state is recovered to failed while leaving success untouched`() = runBlocking {
        val dao = FakeSyncStateDao()
        dao.upsert(TransitSyncStateEntity("KMB", TransitDatasets.ROUTES, TransitSyncStatus.SYNCING, lastSuccessAt = 100L))
        dao.upsert(TransitSyncStateEntity("CTB", TransitDatasets.ROUTES, TransitSyncStatus.SUCCESS, lastSuccessAt = 200L))

        val updated = dao.markStaleSyncingAsFailed(TransitSyncManager.STALE_SYNCING_REASON)

        assertEquals(1, updated)
        assertEquals(TransitSyncStatus.FAILED, dao.get("KMB", TransitDatasets.ROUTES)?.status)
        assertEquals(TransitSyncManager.STALE_SYNCING_REASON, dao.get("KMB", TransitDatasets.ROUTES)?.lastError)
        assertEquals(TransitSyncStatus.SUCCESS, dao.get("CTB", TransitDatasets.ROUTES)?.status)
    }

    @Test
    fun `refreshPersistedStatus loads enabled failed operators in rollout order`() = runBlocking {
        val dao = FakeSyncStateDao()
        dao.upsert(TransitSyncStateEntity("NLB", TransitDatasets.STOPS, TransitSyncStatus.FAILED, lastSuccessAt = 100L))
        dao.upsert(TransitSyncStateEntity("CTB", TransitDatasets.ROUTES, TransitSyncStatus.FAILED, lastSuccessAt = 200L))
        dao.upsert(TransitSyncStateEntity("GMB", TransitDatasets.ROUTES, TransitSyncStatus.FAILED, lastSuccessAt = 300L))
        dao.upsert(TransitSyncStateEntity("KMB", TransitDatasets.ROUTES, TransitSyncStatus.SUCCESS, lastSuccessAt = 400L))

        val manager = TransitSyncManager(
            operatorDao = FakeOperatorDao(),
            syncStateDao = dao,
            fetchers = emptyList(),
            scheduler = FakeScheduler(),
            connectivityChecker = FakeConnectivityChecker(online = true),
            enabledOperatorsProvider = { listOf("KMB", "CTB", "NLB") },
            finalRetryCooldownMs = 0L,
            runStartupRecovery = false
        )

        manager.refreshPersistedStatus()

        assertEquals(listOf("CTB", "NLB"), manager.uiState.value.failedOperators)
        assertEquals(400L, manager.uiState.value.lastSuccessAt)
    }

    @Test
    fun `formatFailureTrailingInfo formats single two and many failed operators`() {
        assertEquals("CTB 部份資料更新失敗", formatFailureTrailingInfo(listOf("CTB")))
        assertEquals("KMB/CTB 部份更新失敗", formatFailureTrailingInfo(listOf("KMB", "CTB")))
        assertEquals(MULTIPLE_FAILURES_LABEL, formatFailureTrailingInfo(listOf("KMB", "CTB", "NLB")))
    }
}
