package com.example.lifeapp.feature.weather.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.lifeapp.core.util.AutoRefreshDelegate
import com.example.lifeapp.feature.weather.data.model.WeatherUiState
import com.example.lifeapp.feature.weather.data.repository.WeatherRepository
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
class WeatherViewModel @Inject constructor(
    private val weatherRepository: WeatherRepository
) : ViewModel() {

    companion object {
        const val RESUME_COOLDOWN_MILLIS = 3000L
    }

    private val _uiState = MutableStateFlow(WeatherUiState())
    val uiState: StateFlow<WeatherUiState> = _uiState.asStateFlow()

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
                val roomCache = weatherRepository.getWeatherCacheState()
                val cachedUpdateTime = roomCache?.updateTime.orEmpty()
                if (roomCache != null && cachedUpdateTime.isNotBlank()) {
                    val cachedDistrictTemps = roomCache.districtTemperatures.orEmpty()
                    val cachedHumidity = roomCache.humidityValue
                        ?: cachedDistrictTemps.firstOrNull { it.humidityValue != null }?.humidityValue
                    _uiState.update { current ->
                        if (current.updateTime.isEmpty()) {
                            current.copy(
                                isLoading = false,
                                updateTime = cachedUpdateTime,
                                todayForecast = roomCache.todayForecast.orEmpty(),
                                generalSituation = roomCache.generalSituation.orEmpty(),
                                outlook = roomCache.outlook.orEmpty(),
                                tcInfo = roomCache.tcInfo.orEmpty(),
                                fireDangerWarning = roomCache.fireDangerWarning.orEmpty(),
                                warningSummary = roomCache.warningSummary.orEmpty(),
                                districtTemperatures = cachedDistrictTemps,
                                districtRainfall = roomCache.districtRainfall.orEmpty(),
                                humidityValue = cachedHumidity,
                                uvIndexInfo = roomCache.uvIndexInfo,
                                nineDayForecast = roomCache.nineDayForecast.orEmpty()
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

        loadWeatherData(isSilent = false)
    }

    private suspend fun performAutoRefresh() {
        loadWeatherData(isSilent = true)
        fetchJob?.join()
    }

    fun loadWeatherData(isSilent: Boolean = false) {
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
                val previousData = _uiState.value.takeIf { it.updateTime.isNotEmpty() }
                val result = weatherRepository.fetchWeatherInfo(previousState = previousData)

                if (result.updateTime.isNotEmpty()) {
                    lastSuccessfulFetchTimeMs = clockMillis()
                    _uiState.update { current ->
                        result.copy(
                            isLoading = false,
                            isRefreshing = false,
                            isApparentTempMode = current.isApparentTempMode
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
                        ?.let { "加載天氣失敗: $it" }
                        ?: "無法取得天氣資料，請檢查網絡連線。"
                    current.copy(
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = if (shouldShowError) message else current.errorMessage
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
