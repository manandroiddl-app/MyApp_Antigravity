package com.example.lifeapp.feature.traffic.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.lifeapp.core.util.AutoRefreshDelegate
import com.example.lifeapp.feature.traffic.data.model.TrafficUiState
import com.example.lifeapp.feature.traffic.data.repository.TrafficRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TrafficViewModel @Inject constructor(
    private val repository: TrafficRepository
) : ViewModel() {

    companion object {
        const val RESUME_COOLDOWN_MILLIS = 3000L
    }

    private val _uiState = MutableStateFlow(TrafficUiState())
    val uiState: StateFlow<TrafficUiState> = _uiState.asStateFlow()

    private var fetchJob: Job? = null
    private var isCurrentFetchSilent: Boolean = false
    private var lastSuccessfulFetchTimeMs: Long = 0L

    internal var clockMillis: () -> Long = { System.currentTimeMillis() }

    private val autoRefreshDelegate = AutoRefreshDelegate(viewModelScope) {
        performAutoRefresh()
    }

    init {
        loadRoomCache()
    }

    private fun loadRoomCache() {
        viewModelScope.launch {
            if (_uiState.value.updateTime.isEmpty()) {
                val roomCache = repository.getTrafficCacheState()
                val cachedUpdateTime = roomCache?.updateTime.orEmpty()
                if (roomCache != null && cachedUpdateTime.isNotEmpty()) {
                    _uiState.update { current ->
                        if (current.updateTime.isEmpty()) {
                            current.copy(
                                isLoading = false,
                                trafficNews = roomCache.trafficNews.orEmpty(),
                                updateTime = cachedUpdateTime
                            )
                        } else {
                            current
                        }
                    }
                }
            }
        }
    }

    fun startAutoRefresh() {
        autoRefreshDelegate.start()
    }

    fun stopAutoRefresh() {
        autoRefreshDelegate.stop()
    }

    fun onResumeRefresh(cooldownMillis: Long = RESUME_COOLDOWN_MILLIS) {
        val now = clockMillis()
        val hasFreshData = lastSuccessfulFetchTimeMs > 0L &&
            _uiState.value.updateTime.isNotEmpty() &&
            (now - lastSuccessfulFetchTimeMs) < cooldownMillis
        if (hasFreshData) return

        loadTrafficData(isSilent = false)
    }

    private suspend fun performAutoRefresh() {
        loadTrafficData(isSilent = true)
        fetchJob?.join()
    }

    fun loadTrafficData(isSilent: Boolean = false) {
        if (fetchJob?.isActive == true) {
            if (!isSilent && isCurrentFetchSilent) {
                isCurrentFetchSilent = false
                _uiState.update { current ->
                    current.copy(
                        isRefreshing = true,
                        errorMessage = null
                    )
                }
            }
            return
        }

        isCurrentFetchSilent = isSilent
        fetchJob = viewModelScope.launch {
            _uiState.update { current ->
                current.copy(
                    isLoading = if (!isSilent && current.updateTime.isEmpty()) true else current.isLoading,
                    isRefreshing = !isSilent,
                    errorMessage = null
                )
            }

            try {
                val result = repository.fetchTrafficNews()

                if (result.updateTime.isNotEmpty()) {
                    lastSuccessfulFetchTimeMs = clockMillis()
                    _uiState.update {
                        result.copy(
                            isLoading = false,
                            isRefreshing = false
                        )
                    }
                } else {
                    _uiState.update { current ->
                        val shouldShowError = !isCurrentFetchSilent
                        current.copy(
                            isLoading = false,
                            isRefreshing = false,
                            errorMessage = if (shouldShowError) result.errorMessage else current.errorMessage
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { current ->
                    val shouldShowError = !isCurrentFetchSilent
                    val message = e.localizedMessage?.takeIf { it.isNotBlank() }
                        ?.let { "無法取得交通消息：$it" }
                        ?: "無法取得交通消息，請檢查網絡連線。"
                    current.copy(
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = if (shouldShowError) message else current.errorMessage
                    )
                }
            }
        }
    }

    fun refresh() {
        loadTrafficData(isSilent = false)
    }

    fun clearErrorMessage() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        stopAutoRefresh()
    }
}
