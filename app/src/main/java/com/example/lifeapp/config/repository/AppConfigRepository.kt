package com.example.lifeapp.config.repository

import com.example.lifeapp.config.api.AppConfigApiService
import com.example.lifeapp.config.model.AppConfig
import com.example.lifeapp.config.model.GlobalAnnouncement
import com.example.lifeapp.config.model.HubCardConfig
import com.example.lifeapp.config.model.HubConfig
import com.example.lifeapp.core.util.DateTimeUtils
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ConfigLoadResult {
    data object Success : ConfigLoadResult
    data object AlreadyRefreshing : ConfigLoadResult
    data class Failure(val message: String) : ConfigLoadResult
}

@Singleton
class AppConfigRepository @Inject constructor(
    private val configApiService: AppConfigApiService,
    private val gson: Gson
) {
    // 指向 MyApp_Antigravity 倉庫 main 分支根目錄的 config.json Raw 網址
    private val rawConfigUrl = "https://raw.githubusercontent.com/manandroiddl-app/MyApp_Antigravity/refs/heads/main/config.json"

    private val defaultConfig = AppConfig(
        globalAnnouncement = null,
        hubScreen = HubConfig(
            showDebugTools = true,
            cards = listOf(
                HubCardConfig("weather", "香港天氣", "警告、特別提示、分區氣溫/濕度/UV及預報", "☀️", true, null),
                HubCardConfig("traffic", "交通消息", "特別交通預告及即時路況", "🚗", true, null),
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

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    suspend fun loadRemoteConfig(): ConfigLoadResult = withContext(Dispatchers.IO) {
        if (!_isRefreshing.compareAndSet(expect = false, update = true)) {
            return@withContext ConfigLoadResult.AlreadyRefreshing
        }
        try {
            val cacheBustingUrl = "$rawConfigUrl?t=${System.currentTimeMillis()}"
            val jsonObject = configApiService.getRemoteConfigRaw(cacheBustingUrl)
            val parsedDto = gson.fromJson(jsonObject, RawAppConfigDto::class.java)
                ?: return@withContext recordFailure("設定檔內容為空")

            _appConfig.value = parsedDto.toAppConfig(defaultConfig)
            _lastUpdatedTime.value = DateTimeUtils.nowFormatted()
            _errorMessage.value = null
            ConfigLoadResult.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val detail = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            recordFailure(detail)
        } finally {
            _isRefreshing.value = false
        }
    }

    private fun recordFailure(detail: String): ConfigLoadResult.Failure {
        val message = "無法連接 GitHub，請檢查 rawConfigUrl 網址是否正確。錯誤: $detail"
        _errorMessage.value = message
        return ConfigLoadResult.Failure(detail)
    }

    // Nullable DTO prevents Gson from injecting nulls into non-nullable Kotlin properties.
    private data class RawAppConfigDto(
        @SerializedName("global_announcement")
        val globalAnnouncement: RawGlobalAnnouncementDto? = null,
        @SerializedName("hub_screen")
        val hubScreen: RawHubConfigDto? = null
    ) {
        fun toAppConfig(fallback: AppConfig): AppConfig {
            val announcement = globalAnnouncement?.let { raw ->
                GlobalAnnouncement(
                    enabled = raw.enabled ?: false,
                    title = raw.title.orEmpty(),
                    message = raw.message.orEmpty(),
                    level = raw.level?.takeIf { it.isNotBlank() } ?: "info"
                )
            }
            val hub = hubScreen?.let { rawHub ->
                val cards = rawHub.cards?.mapNotNull { rawCard ->
                    val id = rawCard?.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    HubCardConfig(
                        id = id,
                        title = rawCard.title.orEmpty(),
                        subtitle = rawCard.subtitle.orEmpty(),
                        icon = rawCard.icon?.takeIf { it.isNotBlank() } ?: "📌",
                        enabled = rawCard.enabled ?: true,
                        badge = rawCard.badge
                    )
                } ?: fallback.hubScreen.cards
                HubConfig(
                    showDebugTools = rawHub.showDebugTools ?: false,
                    cards = cards
                )
            } ?: fallback.hubScreen

            return AppConfig(
                globalAnnouncement = announcement,
                hubScreen = hub
            )
        }
    }

    private data class RawGlobalAnnouncementDto(
        val enabled: Boolean? = null,
        val title: String? = null,
        val message: String? = null,
        val level: String? = null
    )

    private data class RawHubConfigDto(
        @SerializedName("show_debug_tools")
        val showDebugTools: Boolean? = null,
        val cards: List<RawHubCardConfigDto?>? = null
    )

    private data class RawHubCardConfigDto(
        val id: String? = null,
        val title: String? = null,
        val subtitle: String? = null,
        val icon: String? = null,
        val enabled: Boolean? = null,
        val badge: String? = null
    )
}
