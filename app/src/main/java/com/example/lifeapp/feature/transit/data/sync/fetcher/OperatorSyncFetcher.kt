package com.example.lifeapp.feature.transit.data.sync.fetcher

import com.example.lifeapp.feature.transit.data.sync.OperatorSyncResult
import com.example.lifeapp.feature.transit.data.sync.PendingRetryPlan
import com.example.lifeapp.feature.transit.data.sync.SyncMode

interface OperatorSyncFetcher {
    val operatorCode: String

    suspend fun sync(
        mode: SyncMode,
        syncStartAt: Long,
        onProgress: (String) -> Unit
    ): OperatorSyncResult

    /**
     * Targeted second-pass retry executed sequentially after all operators finish Pass 1.
     * Reuses the original [PendingRetryPlan.syncStartAt] so a full recovery can safely
     * complete stale pruning without re-downloading already-succeeded items.
     */
    suspend fun retryPending(
        plan: PendingRetryPlan,
        mode: SyncMode,
        onProgress: (String) -> Unit
    ): OperatorSyncResult? = null
}
