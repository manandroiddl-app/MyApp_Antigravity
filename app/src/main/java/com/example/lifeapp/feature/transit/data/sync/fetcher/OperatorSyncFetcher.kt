package com.example.lifeapp.feature.transit.data.sync.fetcher

import com.example.lifeapp.feature.transit.data.sync.OperatorSyncResult
import com.example.lifeapp.feature.transit.data.sync.SyncMode

interface OperatorSyncFetcher {
    val operatorCode: String

    suspend fun sync(
        mode: SyncMode,
        syncStartAt: Long,
        onProgress: (String) -> Unit
    ): OperatorSyncResult
}
