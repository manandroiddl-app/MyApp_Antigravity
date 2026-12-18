package com.example.lifeapp.config.repository

import com.example.lifeapp.config.api.AppConfigApiService
import com.example.lifeapp.config.model.AppConfig
import com.example.lifeapp.config.model.GlobalAnnouncement
import com.example.lifeapp.config.model.HubCardConfig
import com.example.lifeapp.config.model.HubConfig
import com.example.lifeapp.core.util.DateTimeUtils
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppConfigRepository @Inject constructor(
    private val configApiService: AppConfigApiService
) {
    // 指向 MyApp_Antigravity 倉庫 main 分支根目錄的 config.json Raw 網址
    private val rawConfigUrl = "https://raw.githubusercontent.com/manandroiddl-app/MyApp_Antigravity/refs/heads/main/config.json"

    private val defaultConfig = AppConfig(
        globalAnnouncement = null,
        hubScreen = HubConfig(
            showDebugTools = true,
            cards = listOf(
                HubCardConfig("weather", "香港天氣", "警告、特別提示、分區氣溫/濕度/UV及預報", "☀️", true, null),
                HubCardConfig("traffic", "交通消息", "特別交通預告及即時路況", "🚗", true, "即將推出"),
                HubCardConfig("bus", "交通工具到站時間", "九巴 ETA 搜尋與 1 分鐘定時自動更新", "🚌", true, "即將推出")
            )
        )
    )

    private val _appConfig = MutableStateFlow(defaultConfig)
    val appConfig: StateFlow<AppConfig> = _appConfig.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _lastUpdatedTime = MutableStateFlow<String?>(null)
    val lastUpdatedTime: StateFlow<String?> = _lastUpdatedTime.asStateFlow()

    suspend fun loadRemoteConfig() {
        withContext(Dispatchers.IO) {
            if (!_isRefreshing.compareAndSet(expect = false, update = true)) return@withContext
            try {
                runCatching {
                    val cacheBustingUrl = "$rawConfigUrl?t=${System.currentTimeMillis()}"
                    val jsonObject = configApiService.getRemoteConfigRaw(cacheBustingUrl)
                    val parsedConfig = Gson().fromJson(jsonObject, AppConfig::class.java)

                    if (parsedConfig != null) {
                        // 複製物件強制產生新引用，觸發 StateFlow 重新發射
                        _appConfig.value = parsedConfig.copy()
                        _lastUpdatedTime.value = DateTimeUtils.nowFormatted()
                    }
                }.onFailure { e ->
                    _appConfig.value = _appConfig.value.copy(
                        globalAnnouncement = GlobalAnnouncement(
                            enabled = true,
                            title = "Remote Config 讀取失敗",
                            message = "無法連接 GitHub，請檢查 rawConfigUrl 網址是否正確。錯誤: ${e.localizedMessage}",
                            level = "warning"
                        )
                    )
                }
            } finally {
                _isRefreshing.value = false
            }
        }
    }
}
