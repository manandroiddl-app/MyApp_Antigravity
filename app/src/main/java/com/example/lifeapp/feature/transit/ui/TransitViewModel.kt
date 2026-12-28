package com.example.lifeapp.feature.transit.ui

import androidx.lifecycle.ViewModel
import com.example.lifeapp.feature.transit.data.sync.TransitSyncManager
import com.example.lifeapp.feature.transit.data.sync.TransitSyncUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class TransitViewModel @Inject constructor(
    private val syncManager: TransitSyncManager
) : ViewModel() {

    val syncState: StateFlow<TransitSyncUiState> = syncManager.uiState

    fun triggerFullRefresh() {
        syncManager.startFullRefresh()
    }

    fun clearCompletionMessage() {
        syncManager.clearCompletionMessage()
    }
}
