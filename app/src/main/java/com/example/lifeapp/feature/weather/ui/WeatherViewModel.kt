package com.example.lifeapp.feature.weather.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.lifeapp.core.util.AutoRefreshDelegate
import com.example.lifeapp.feature.weather.data.model.WeatherUiState
import com.example.lifeapp.feature.weather.data.repository.WeatherRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class WeatherViewModel @Inject constructor(
    private val weatherRepository: WeatherRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(WeatherUiState())
    val uiState: StateFlow<WeatherUiState> = _uiState.asStateFlow()

    private var fetchJob: Job? = null

    private val autoRefreshDelegate = AutoRefreshDelegate(viewModelScope) {
        loadWeatherData(isSilent = true)
    }

    init {
        loadRoomCache()
    }

    private fun loadRoomCache() {
        viewModelScope.launch {
            if (_uiState.value.updateTime.isEmpty()) {
                val roomCache = weatherRepository.getWeatherCacheState()
                if (roomCache != null) {
                    _uiState.value = roomCache.copy(
                        isLoading = false,
                        isRefreshing = false,
                        isApparentTempMode = _uiState.value.isApparentTempMode
                    )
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

    fun loadWeatherData(isSilent: Boolean = false) {
        if (fetchJob?.isActive == true) return

        fetchJob = viewModelScope.launch {
            _uiState.update { current ->
                current.copy(
                    isLoading = if (!isSilent && current.updateTime.isEmpty()) true else current.isLoading,
                    isRefreshing = !isSilent,
                    errorMessage = null
                )
            }

            try {
                val result = weatherRepository.fetchWeatherInfo()

                if (result.updateTime.isNotEmpty()) {
                    _uiState.update { current ->
                        result.copy(
                            isLoading = false,
                            isRefreshing = false,
                            isApparentTempMode = current.isApparentTempMode
                        )
                    }
                } else {
                    _uiState.update { current ->
                        current.copy(
                            isLoading = false,
                            isRefreshing = false,
                            errorMessage = result.errorMessage
                        )
                    }
                }
            } catch (e: Exception) {
                _uiState.update { current ->
                    current.copy(
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = "加載天氣失敗: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    fun toggleTemperatureMode() {
        _uiState.update { currentState ->
            currentState.copy(isApparentTempMode = !currentState.isApparentTempMode)
        }
    }

    fun refresh() {
        loadWeatherData(isSilent = false)
    }

    fun clearErrorMessage() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        stopAutoRefresh()
    }
}
