package com.example.lifeapp.feature.transit.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.example.lifeapp.feature.transit.data.sync.TransitSyncManager
import com.example.lifeapp.feature.transit.data.sync.TransitSyncScheduler
import com.example.lifeapp.feature.transit.data.sync.TransitSyncUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TransitViewModel @Inject constructor(
    private val syncManager: TransitSyncManager,
    private val syncScheduler: TransitSyncScheduler
) : ViewModel() {

    val syncState: StateFlow<TransitSyncUiState> = syncManager.uiState

    init {
        viewModelScope.launch {
            syncScheduler.observeManualSyncWorkInfo().collect { infos ->
                val active = infos.any {
                    it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
                }
                if (!active) {
                    syncManager.onWorkStateInactiveIfIdle()
                }
            }
        }
    }

    fun triggerFullRefresh() {
        syncManager.startFullRefresh()
    }

    fun clearCompletionMessage() {
        syncManager.clearCompletionMessage()
    }
}
