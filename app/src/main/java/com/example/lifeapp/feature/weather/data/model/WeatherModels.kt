package com.example.lifeapp.feature.weather.data.model

// 1. Persisted Room JSON cache model (keeps legacy field names for backward compatibility)
data class WeatherCacheState(
    val updateTime: String? = "",
    val todayForecast: String? = "",
    val generalSituation: String? = "",
    val outlook: String? = "",
    val tcInfo: String? = "",
    val fireDangerWarning: String? = "",
    val warningSummary: List<WeatherWarningItem>? = emptyList(),
    val districtTemperatures: List<DistrictTemperature>? = emptyList(),
    val districtRainfall: List<DistrictRainfall>? = emptyList(),
    val humidityValue: Int? = null,
    val uvIndexInfo: UvIndexInfo? = null,
    val nineDayForecast: List<NineDayForecastItem>? = emptyList()
)

// 2. UI 狀態模型
data class WeatherUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val updateTime: String = "",
    val todayForecast: String = "",
    val generalSituation: String = "",
    val outlook: String = "",
    val tcInfo: String = "",
    val fireDangerWarning: String = "",
    val warningSummary: List<WeatherWarningItem> = emptyList(),
    val districtTemperatures: List<DistrictTemperature> = emptyList(),
    val districtRainfall: List<DistrictRainfall> = emptyList(),
    val humidityValue: Int? = null,
    val uvIndexInfo: UvIndexInfo? = null,
    val nineDayForecast: List<NineDayForecastItem> = emptyList(),
    val isApparentTempMode: Boolean = false,
    val errorMessage: String? = null
)

// 3. 天氣警告項目 (支援聚合多條提示)
data class WeatherWarningItem(
    val code: String = "",
    val name: String = "",
    val details: String = "",
    val detailsList: List<String> = emptyList(),
    val source: String = ""
) {
    companion object {
        const val SOURCE_WARNSUM = "WARNSUM"
        const val SOURCE_SWT = "SWT"
        const val SOURCE_HSWW = "HSWW"
    }

    fun isTcPre8(): Boolean = code == "WTCPRE8"

    fun resolvedSource(): String = when {
        source.isNotBlank() -> source
        code == "SWT" -> SOURCE_SWT
        code.startsWith("WHSWW_") -> SOURCE_HSWW
        else -> SOURCE_WARNSUM
    }

    fun getIconUrl(): String? {
        return when (code) {
            "WHSWW_AMBER" -> "https://noheatstress.hk/wp-content/themes/flatsome-child/images/hot-warning-yellow3.png"
            "WHSWW_RED" -> "https://noheatstress.hk/wp-content/themes/flatsome-child/images/hot-warning-red3.png"
            "WHSWW_BLACK" -> "https://noheatstress.hk/wp-content/themes/flatsome-child/images/hot-warning-black3.png"
            else -> {
                val iconName = when (code) {
                    "WFROST" -> "frost"
                    "WHOT" -> "vhot"
                    "WCOLD" -> "cold"
                    "WMSGNL" -> "sms"
                    "WFNTSA" -> "ntfl"
                    "WL" -> "landslip"
                    "WTMW" -> "tsunami-warn"
                    "WTS" -> "ts"
                    "WFIREY" -> "firey"
                    "WFIRER" -> "firer"
                    "TC1" -> "tc1"
                    "TC3" -> "tc3"
                    "TC8NE" -> "tc8ne"
                    "TC8SE" -> "tc8b"
                    "TC8SW" -> "tc8c"
                    "TC8NW" -> "tc8d"
                    "TC9" -> "tc9"
                    "TC10" -> "tc10"
                    "WRAINA" -> "raina"
                    "WRAINR" -> "rainr"
                    "WRAINB" -> "rainb"
                    "WTCPRE8" -> "tc8ne"
                    else -> null
                }
                iconName?.let { "https://www.hko.gov.hk/tc/wxinfo/dailywx/images/$it.gif" }
            }
        }
    }
}

// 3. 分區氣溫
data class DistrictTemperature(
    val placeTc: String = "",
    val placeEn: String = "",
    val tempValue: Int = 0,
    val apparentTempValue: Double? = null,
    val unit: String = "°C",
    val humidityValue: Int? = null
)

// 4. 分區雨量
data class DistrictRainfall(
    val placeTc: String = "",
    val placeEn: String = "",
    val min: Int = 0,
    val max: Int = 0,
    val unit: String = "mm"
)

// 5. 紫外線指數
data class UvIndexInfo(
    val value: String = "0",
    val desc: String = "低"
)

// 6. 九天天氣預報項目
data class NineDayForecastItem(
    val forecastDate: String = "",
    val week: String = "",
    val forecastWeather: String = "",
    val forecastMaxtemp: ForecastVal = ForecastVal(),
    val forecastMintemp: ForecastVal = ForecastVal(),
    val forecastRh: ForecastRhRange = ForecastRhRange(),
    val psr: String = "",
    val wind: String = "",
    val iconCode: Int = 0
)

data class ForecastVal(
    val value: Int = 0,
    val unit: String = "°C"
)

data class ForecastRhRange(
    val minrh: Int = 0,
    val maxrh: Int = 0,
    val unit: String = "%"
)
