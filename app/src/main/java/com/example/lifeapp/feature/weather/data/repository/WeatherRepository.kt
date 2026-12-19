package com.example.lifeapp.feature.weather.data.repository

import android.util.Log
import com.example.lifeapp.core.cache.BaseCacheRepository
import com.example.lifeapp.core.cache.GenericCacheDao
import com.example.lifeapp.core.util.DateTimeUtils
import com.example.lifeapp.feature.weather.data.api.HkoApiService
import com.example.lifeapp.feature.weather.data.model.DistrictRainfall
import com.example.lifeapp.feature.weather.data.model.DistrictTemperature
import com.example.lifeapp.feature.weather.data.model.ForecastRhRange
import com.example.lifeapp.feature.weather.data.model.ForecastVal
import com.example.lifeapp.feature.weather.data.model.NineDayForecastItem
import com.example.lifeapp.feature.weather.data.model.UvIndexInfo
import com.example.lifeapp.feature.weather.data.model.WeatherCacheState
import com.example.lifeapp.feature.weather.data.model.WeatherUiState
import com.example.lifeapp.feature.weather.data.model.WeatherWarningItem
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.exp
import kotlin.math.roundToInt

@Singleton
class WeatherRepository @Inject constructor(
    private val hkoApiService: HkoApiService,
    genericCacheDao: GenericCacheDao,
    gson: Gson
) : BaseCacheRepository<WeatherCacheState>(
    genericCacheDao = genericCacheDao,
    gson = gson,
    cacheKey = "WEATHER_UI_CACHE",
    clazz = WeatherCacheState::class.java
) {
    private val nameMap = mapOf(
        "香港天文台" to "Hong Kong Observatory",
        "赤鱲角" to "Chek Lap Kok",
        "長洲" to "Cheung Chau",
        "清水灣" to "Clear Water Bay",
        "深水灣" to "Deep Water Bay",
        "跑馬地" to "Happy Valley",
        "香港公園" to "Hong Kong Park",
        "啟德跑道公園" to "Kai Tak Runway Park",
        "京士柏" to "King's Park",
        "九龍城" to "Kowloon City",
        "觀塘" to "Kwun Tong",
        "南丫島" to "Lamma Island",
        "流浮山" to "Lau Fau Shan",
        "昂坪" to "Ngong Ping",
        "坪洲" to "Peng Chau",
        "西貢" to "Sai Kung",
        "沙田" to "Sha Tin",
        "深水埗" to "Sham Shui Po",
        "筲箕灣" to "Shau Kei Wan",
        "石崗" to "Shek Kong",
        "赤柱" to "Stanley",
        "打鼓嶺" to "Ta Kwu Ling",
        "大美督" to "Tai Mei Tuk",
        "大帽山" to "Tai Mo Shan",
        "大埔" to "Tai Po",
        "大老山" to "Tate's Cairn",
        "將軍澳" to "Tseung Kwan O",
        "青衣" to "Tsing Yi",
        "荃灣可觀" to "Tsuen Wan Ho Koon",
        "荃灣城門谷" to "Tsuen Wan Shing Mun Valley",
        "屯門" to "Tuen Mun",
        "黃竹坑" to "Wong Chuk Hang",
        "黃大仙" to "Wong Tai Sin",
        "元朗公園" to "Yuen Long Park",
        "中西區" to "Central & Western",
        "灣仔" to "Wan Chai",
        "灣仔區" to "Wan Chai District",
        "東區" to "Eastern District",
        "南區" to "Southern District",
        "油尖旺" to "Yau Tsim Mong",
        "深水埗區" to "Sham Shui Po District",
        "九龍城區" to "Kowloon City District",
        "黃大仙區" to "Wong Tai Sin District",
        "觀塘區" to "Kwun Tong District",
        "葵青" to "Kwai Tsing",
        "葵青區" to "Kwai Tsing District",
        "荃灣" to "Tsuen Wan",
        "荃灣區" to "Tsuen Wan District",
        "屯門區" to "Tuen Mun District",
        "元朗" to "Yuen Long",
        "元朗區" to "Yuen Long District",
        "北區" to "North District",
        "大埔區" to "Tai Po District",
        "沙田區" to "Sha Tin District",
        "西貢區" to "Sai Kung District",
        "離島" to "Islands",
        "離島區" to "Islands District"
    )

    private val windStationAliasMap = mapOf(
        "沙田" to listOf("沙田"),
        "大埔" to listOf("大埔"),
        "西貢" to listOf("西貢"),
        "屯門" to listOf("屯門"),
        "將軍澳" to listOf("將軍澳"),
        "青衣" to listOf("青衣"),
        "赤鱲角" to listOf("赤鱲角"),
        "長洲" to listOf("長洲"),
        "流浮山" to listOf("流浮山"),
        "黃竹坑" to listOf("黃竹坑"),
        "坪洲" to listOf("坪洲"),
        "打鼓嶺" to listOf("打鼓嶺"),
        "昂坪" to listOf("昂坪"),
        "石崗" to listOf("石崗"),
        "大老山" to listOf("大老山"),
        "大帽山" to listOf("大帽山"),
        "京士柏" to listOf("京士柏", "九龍城", "黃大仙", "觀塘", "深水埗", "油尖旺"),
        "香港公園" to listOf("香港公園", "中西區", "灣仔", "跑馬地"),
        "筲箕灣" to listOf("筲箕灣", "東區"),
        "赤柱" to listOf("赤柱", "深水灣", "南區"),
        "啟德跑道公園" to listOf("啟德跑道公園", "啟德")
    )

    private val highAltitudeStations = setOf("大帽山", "大老山", "昂坪")

    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    suspend fun getWeatherCacheState(): WeatherCacheState? = withContext(ioDispatcher) {
        loadFromCache()
    }

    suspend fun fetchWeatherInfo(previousState: WeatherUiState? = null): WeatherUiState =
        withContext(ioDispatcher) {
            try {
                val (
                    rawRealtime,
                    rawToday,
                    rawNineDay,
                    rawWarningSum,
                    rawWarningDetail,
                    rawSwt,
                    rawHsww,
                    rawWindCsv
                ) = coroutineScope {
                    val realtimeDeferred = async { safeCall("rhrread") { hkoApiService.getRealtimeWeatherRaw() } }
                    val todayDeferred = async { safeCall("flw") { hkoApiService.getTodayForecastRaw() } }
                    val nineDayDeferred = async { safeCall("fnd") { hkoApiService.getNineDayForecastRaw() } }
                    val warningSumDeferred = async { safeCall("warnsum") { hkoApiService.getWarningSummaryRaw() } }
                    val warningDetailDeferred = async { safeCall("warningInfo") { hkoApiService.getWarningInfoRaw() } }
                    val swtDeferred = async { safeCall("swt") { hkoApiService.getSpecialWeatherTipsRaw() } }
                    val hswwDeferred = async { safeCall("hsww") { hkoApiService.getHeatStressWarningRaw() } }
                    val windCsvDeferred = async { safeCall("windCsv") { hkoApiService.getRegionalWindCsv().use { it.string() } } }

                    WeatherRawResponses(
                        realtime = realtimeDeferred.await(),
                        today = todayDeferred.await(),
                        nineDay = nineDayDeferred.await(),
                        warningSum = warningSumDeferred.await(),
                        warningDetail = warningDetailDeferred.await(),
                        swt = swtDeferred.await(),
                        hsww = hswwDeferred.await(),
                        windCsv = windCsvDeferred.await()
                    )
                }

                if (rawRealtime == null && rawToday == null && rawNineDay == null) {
                    return@withContext WeatherUiState(
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = "無法取得天氣資料，請檢查網絡連線。"
                    )
                }

                val windSpeedMap = parseWindCsv(rawWindCsv)

                val detailsMap = mutableMapOf<String, String>()
                rawWarningDetail.optObject()?.optArray("details")?.forEach { elem ->
                    try {
                        val obj = elem.optObject() ?: return@forEach
                        val code = obj.optString("warningStatementCode")
                        val contentsArr = obj.optArray("contents")
                        val contents = if (contentsArr != null) {
                            buildString {
                                contentsArr.forEach { contentElem ->
                                    val line = contentElem.optString()
                                    if (line.isNotBlank()) append(line).append("\n\n")
                                }
                            }.trim()
                        } else ""
                        if (code.isNotBlank()) detailsMap[code] = contents
                    } catch (e: Exception) {
                        Log.e("WeatherRepo", "Warning detail parse error", e)
                    }
                }

                val previousWarnings = previousState?.warningSummary.orEmpty()
                val previousDetailsByCode = previousWarnings
                    .filter { it.details.isNotBlank() }
                    .associate { it.code to it.details }

                val warnsumWarnings = mutableListOf<WeatherWarningItem>()
                rawWarningSum.optObject()?.let { warnObj ->
                    warnObj.keySet().forEach { key ->
                        try {
                            val itemObj = warnObj.optObject(key) ?: return@forEach
                            val actionCode = itemObj.optString("actionCode")
                            if (actionCode.equals("CANCEL", ignoreCase = true)) return@forEach

                            val name = itemObj.optString("name").ifBlank { key }
                            val code = itemObj.optString("code").ifBlank { key }
                            if (code.equals("CANCEL", ignoreCase = true)) return@forEach

                            val detail = detailsMap[code]
                                ?: (if (rawWarningDetail == null) previousDetailsByCode[code] else null)
                                ?: "特別天氣警告生效中，請留意最新廣播。"
                            warnsumWarnings.add(
                                WeatherWarningItem(
                                    code = code,
                                    name = name,
                                    details = detail,
                                    source = WeatherWarningItem.SOURCE_WARNSUM
                                )
                            )
                        } catch (e: Exception) {
                            Log.e("WeatherRepo", "Warning sum parse error", e)
                        }
                    }
                }

                val swtWarnings = mutableListOf<WeatherWarningItem>()
                rawSwt.optObject()?.optArray("swt")?.also { swtArr ->
                    try {
                        val swtList = swtArr.mapNotNull { elem ->
                            elem.optObject()?.optString("desc")?.takeIf { it.isNotBlank() }
                        }
                        if (swtList.isNotEmpty()) {
                            swtWarnings.add(
                                WeatherWarningItem(
                                    code = "SWT",
                                    name = "特別天氣提示",
                                    details = swtList.joinToString("\n\n---\n\n"),
                                    detailsList = swtList,
                                    source = WeatherWarningItem.SOURCE_SWT
                                )
                            )
                        }
                    } catch (e: Exception) {
                        Log.e("WeatherRepo", "SWT parse error", e)
                    }
                }

                val hswwWarnings = mutableListOf<WeatherWarningItem>()
                rawHsww.optObject()?.optObject("hsww")?.also { hswwObj ->
                    try {
                        val actionCode = hswwObj.optString("actionCode")
                        val warningLevel = hswwObj.optString("warningLevel")
                        val issueTime = hswwObj.optString("issueTime")
                        val apiDesc = hswwObj.optString("desc")

                        if (!actionCode.equals("CANCEL", ignoreCase = true) && warningLevel.isNotBlank()) {
                            val upperLevel = warningLevel.uppercase(Locale.US)
                            val levelName = when (upperLevel) {
                                "AMBER" -> "黃色工作暑熱警告"
                                "RED" -> "紅色工作暑熱警告"
                                "BLACK" -> "黑色工作暑熱警告"
                                else -> "工作暑熱警告"
                            }
                            val codeKey = "WHSWW_$upperLevel"
                            val detailMsg = apiDesc.ifBlank {
                                "香港天文台在 $issueTime 發出 $levelName。\n\n暑熱警告表示本港工作或活動環境的暑熱壓力高，請採取適當的防暑措施，補充足夠水分，避免過度勞累。"
                            }

                            hswwWarnings.add(
                                WeatherWarningItem(
                                    code = codeKey,
                                    name = levelName,
                                    details = detailMsg,
                                    source = WeatherWarningItem.SOURCE_HSWW
                                )
                            )
                        }
                    } catch (e: Exception) {
                        Log.e("WeatherRepo", "HSWW parse error", e)
                    }
                }

                val districtList = mutableListOf<DistrictTemperature>()
                val rainfallList = mutableListOf<DistrictRainfall>()
                var globalHumidity: Int? = null
                var uvInfo: UvIndexInfo? = null

                rawRealtime.optObject()?.let { realObj ->
                    val humidityValues = realObj.optObject("humidity")
                        ?.optArray("data")
                        ?.mapNotNull { elem -> elem.optObject()?.optInt("value") }
                        .orEmpty()
                    globalHumidity = if (humidityValues.isNotEmpty()) {
                        humidityValues.average().toInt()
                    } else {
                        null
                    }

                    val uvData = realObj.optObject("uvindex")?.optArray("data")
                    if (uvData != null && uvData.size() > 0) {
                        val uObj = uvData.get(0).optObject()
                        if (uObj != null) {
                            val valStr = uObj.optString("value").ifBlank { "0" }
                            val descStr = uObj.optString("desc").ifBlank { "低" }
                            uvInfo = UvIndexInfo(value = valStr, desc = descStr)
                        }
                    }
                    if (uvInfo == null) {
                        uvInfo = UvIndexInfo(value = "0", desc = "低・夜間或未有數據")
                    }

                    realObj.optObject("temperature")?.optArray("data")?.forEach { elem ->
                        try {
                            val item = elem.optObject() ?: return@forEach
                            val placeTc = item.optString("place")
                            val tempDouble = item.optDouble("value") ?: return@forEach
                            if (placeTc.isBlank()) return@forEach

                            val placeEn = nameMap[placeTc] ?: placeTc
                            val windSpeedKmh = findWindSpeedForPlace(placeTc, windSpeedMap)
                            val apparentTemp = calculateApparentTemperature(
                                temperature = tempDouble,
                                relativeHumidity = (globalHumidity ?: 75).toDouble(),
                                windSpeedKmPerHour = windSpeedKmh
                            )

                            districtList.add(
                                DistrictTemperature(
                                    placeTc = placeTc,
                                    placeEn = placeEn,
                                    tempValue = tempDouble.roundToInt(),
                                    apparentTempValue = apparentTemp,
                                    humidityValue = globalHumidity
                                )
                            )
                        } catch (e: Exception) {
                            Log.e("WeatherRepo", "Temp item parse error", e)
                        }
                    }

                    realObj.optObject("rainfall")?.optArray("data")?.forEach { elem ->
                        try {
                            val item = elem.optObject() ?: return@forEach
                            val placeTc = item.optString("place")
                            if (placeTc.isBlank()) return@forEach

                            val maxVal = item.optInt("max") ?: 0
                            val minVal = item.optInt("min") ?: 0
                            val placeEn = nameMap[placeTc] ?: placeTc

                            rainfallList.add(
                                DistrictRainfall(
                                    placeTc = placeTc,
                                    placeEn = placeEn,
                                    max = maxVal,
                                    min = minVal
                                )
                            )
                        } catch (e: Exception) {
                            Log.e("WeatherRepo", "Rainfall item parse error", e)
                        }
                    }
                }

                val sortedDistricts = districtList.sortedBy { it.placeEn }
                val sortedRainfall = rainfallList.sortedBy { it.placeEn }

                var todayDesc = ""
                var generalSituation = ""
                var outlook = ""
                var tcInfo = ""
                var fireDangerWarning = ""

                rawToday.optObject()?.let { tObj ->
                    todayDesc = tObj.optString("forecastDesc")
                    generalSituation = tObj.optString("generalSituation")
                    outlook = tObj.optString("outlook")
                    tcInfo = tObj.optString("tcInfo")
                    fireDangerWarning = tObj.optString("fireDangerWarning")
                }

                val forecastList = mutableListOf<NineDayForecastItem>()
                rawNineDay.optObject()?.optArray("weatherForecast")?.forEach { elem ->
                    try {
                        val f = elem.optObject() ?: return@forEach
                        val date = f.optString("forecastDate")
                        if (date.isBlank()) return@forEach

                        val week = f.optString("week")
                        val weather = f.optString("forecastWeather")
                        val maxTemp = f.optObject("forecastMaxtemp")?.optInt("value") ?: 0
                        val minTemp = f.optObject("forecastMintemp")?.optInt("value") ?: 0
                        val windStr = f.optString("forecastWind")
                        val minRh = f.optObject("forecastMinrh")?.optInt("value") ?: 0
                        val maxRh = f.optObject("forecastMaxrh")?.optInt("value") ?: 0
                        val psrStr = f.optString("PSR")
                        val iconNum = f.optInt("ForecastIcon") ?: 0

                        forecastList.add(
                            NineDayForecastItem(
                                forecastDate = date,
                                week = week,
                                forecastWeather = weather,
                                forecastMaxtemp = ForecastVal(value = maxTemp, unit = "°C"),
                                forecastMintemp = ForecastVal(value = minTemp, unit = "°C"),
                                forecastRh = ForecastRhRange(minrh = minRh, maxrh = maxRh, unit = "%"),
                                psr = psrStr,
                                wind = windStr,
                                iconCode = iconNum
                            )
                        )
                    } catch (e: Exception) {
                        Log.e("WeatherRepo", "Nine day item parse error", e)
                    }
                }

                val resolvedWarnsum = if (rawWarningSum != null || previousState == null) {
                    warnsumWarnings
                } else {
                    previousWarnings.filter { it.resolvedSource() == WeatherWarningItem.SOURCE_WARNSUM }
                }
                val resolvedSwt = if (rawSwt != null || previousState == null) {
                    swtWarnings
                } else {
                    previousWarnings.filter { it.resolvedSource() == WeatherWarningItem.SOURCE_SWT }
                }
                val resolvedHsww = if (rawHsww != null || previousState == null) {
                    hswwWarnings
                } else {
                    previousWarnings.filter { it.resolvedSource() == WeatherWarningItem.SOURCE_HSWW }
                }
                val resolvedWarnings = (resolvedWarnsum + resolvedSwt + resolvedHsww)
                    .sortedByDescending { it.isTcPre8() }

                val resolvedDistrictTemps = if (rawRealtime != null || previousState == null) {
                    sortedDistricts
                } else {
                    previousState.districtTemperatures
                }
                val resolvedDistrictRainfall = if (rawRealtime != null || previousState == null) {
                    sortedRainfall
                } else {
                    previousState.districtRainfall
                }
                val resolvedHumidity = if (rawRealtime != null || previousState == null) {
                    globalHumidity
                } else {
                    previousState.humidityValue
                        ?: previousState.districtTemperatures.firstOrNull { it.humidityValue != null }?.humidityValue
                }
                val resolvedUvInfo = if (rawRealtime != null || previousState == null) {
                    uvInfo
                } else {
                    previousState.uvIndexInfo
                }
                val resolvedTodayForecast = if (rawToday != null || previousState == null) {
                    todayDesc.ifBlank { "暫無天氣預報詳情。" }
                } else {
                    previousState.todayForecast
                }
                val resolvedGeneralSituation = if (rawToday != null || previousState == null) {
                    generalSituation
                } else {
                    previousState.generalSituation
                }
                val resolvedOutlook = if (rawToday != null || previousState == null) {
                    outlook
                } else {
                    previousState.outlook
                }
                val resolvedTcInfo = if (rawToday != null || previousState == null) {
                    tcInfo
                } else {
                    previousState.tcInfo
                }
                val resolvedFireDanger = if (rawToday != null || previousState == null) {
                    fireDangerWarning
                } else {
                    previousState.fireDangerWarning
                }
                val resolvedNineDayForecast = if (rawNineDay != null || previousState == null) {
                    forecastList
                } else {
                    previousState.nineDayForecast
                }

                val hasAllCoreData = rawRealtime != null && rawToday != null && rawNineDay != null
                val previousUpdateTime = previousState?.updateTime.orEmpty()
                val resolvedUpdateTime = if (hasAllCoreData || previousUpdateTime.isBlank()) {
                    DateTimeUtils.nowFormatted()
                } else {
                    previousUpdateTime
                }

                val newState = WeatherUiState(
                    isLoading = false,
                    isRefreshing = false,
                    warningSummary = resolvedWarnings,
                    districtTemperatures = resolvedDistrictTemps,
                    districtRainfall = resolvedDistrictRainfall,
                    humidityValue = resolvedHumidity,
                    uvIndexInfo = resolvedUvInfo,
                    todayForecast = resolvedTodayForecast,
                    generalSituation = resolvedGeneralSituation,
                    outlook = resolvedOutlook,
                    tcInfo = resolvedTcInfo,
                    fireDangerWarning = resolvedFireDanger,
                    nineDayForecast = resolvedNineDayForecast,
                    updateTime = resolvedUpdateTime,
                    errorMessage = null
                )

                saveToCache(
                    WeatherCacheState(
                        updateTime = newState.updateTime,
                        todayForecast = newState.todayForecast,
                        generalSituation = newState.generalSituation,
                        outlook = newState.outlook,
                        tcInfo = newState.tcInfo,
                        fireDangerWarning = newState.fireDangerWarning,
                        warningSummary = newState.warningSummary,
                        districtTemperatures = newState.districtTemperatures,
                        districtRainfall = newState.districtRainfall,
                        humidityValue = newState.humidityValue,
                        uvIndexInfo = newState.uvIndexInfo,
                        nineDayForecast = newState.nineDayForecast
                    )
                )
                newState
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("WeatherRepo", "Fatal Fetch Error", e)
                WeatherUiState(
                    isLoading = false,
                    isRefreshing = false,
                    errorMessage = "加載天氣失敗: ${e.localizedMessage}"
                )
            }
        }

    internal fun parseWindCsv(csvContent: String?): Map<String, Double> {
        if (csvContent.isNullOrBlank()) return emptyMap()
        val resultMap = mutableMapOf<String, Double>()
        try {
            val lines = csvContent.removePrefix("\uFEFF")
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (lines.size < 2) return emptyMap()

            val headerCols = splitCsvLine(lines[0])
            val stationIdx = headerCols.indexOfFirst {
                it.contains("自動氣象站") || it.contains("Station", ignoreCase = true)
            }.takeIf { it >= 0 } ?: 1
            val speedIdx = headerCols.indexOfFirst {
                it.contains("10分鐘平均風速") || it.contains("Mean Speed", ignoreCase = true)
            }.takeIf { it >= 0 } ?: 3
            val requiredSize = maxOf(stationIdx, speedIdx) + 1

            for (i in 1 until lines.size) {
                val cols = splitCsvLine(lines[i])
                if (cols.size < requiredSize) continue

                val placeName = cols[stationIdx]
                val speed = cols[speedIdx].toDoubleOrNull() ?: continue
                if (placeName.isNotBlank()) {
                    resultMap[placeName] = speed
                }
            }
        } catch (e: Exception) {
            Log.e("WeatherRepo", "Parse wind csv error", e)
        }
        return resultMap
    }

    internal fun findWindSpeedForPlace(placeTc: String, windSpeedMap: Map<String, Double>): Double {
        windSpeedMap[placeTc]?.let { return it }
        for ((station, aliases) in windStationAliasMap) {
            if (aliases.contains(placeTc)) {
                windSpeedMap[station]?.let { return it }
            }
        }
        val lowlandSpeeds = windSpeedMap.entries
            .filterNot { (station, _) -> station in highAltitudeStations }
            .map { it.value }
        val fallbackSource = if (lowlandSpeeds.isNotEmpty()) lowlandSpeeds else windSpeedMap.values
        return fallbackSource.average().takeIf { !it.isNaN() } ?: 5.0
    }

    internal fun calculateApparentTemperature(
        temperature: Double,
        relativeHumidity: Double,
        windSpeedKmPerHour: Double
    ): Double {
        val windSpeedMS = windSpeedKmPerHour / 3.6
        val e = (relativeHumidity / 100.0) * 6.105 * exp((17.27 * temperature) / (237.7 + temperature))
        val apparentTemp = temperature + (0.33 * e) - (0.70 * windSpeedMS) - 4.00
        return String.format(Locale.US, "%.1f", apparentTemp).toDouble()
    }

    private suspend fun <T> safeCall(tag: String, block: suspend () -> T): T? {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("WeatherRepo", "API call failed ($tag)", e)
            null
        }
    }

    private fun splitCsvLine(line: String): List<String> {
        val fields = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        current.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == ',' && !inQuotes -> {
                    fields.add(current.toString().trim())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
            i++
        }
        fields.add(current.toString().trim())
        return fields
    }

    private data class WeatherRawResponses(
        val realtime: JsonElement?,
        val today: JsonElement?,
        val nineDay: JsonElement?,
        val warningSum: JsonElement?,
        val warningDetail: JsonElement?,
        val swt: JsonElement?,
        val hsww: JsonElement?,
        val windCsv: String?
    )

    private fun JsonElement?.optObject(): JsonObject? =
        if (this != null && isJsonObject) asJsonObject else null

    private fun JsonObject.optObject(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.optArray(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonElement?.optString(): String =
        if (this != null && isJsonPrimitive) asJsonPrimitive.asString else ""

    private fun JsonObject.optString(key: String): String =
        get(key).optString()

    private fun JsonElement?.optDouble(): Double? {
        if (this == null || !isJsonPrimitive) return null
        val primitive = asJsonPrimitive
        return when {
            primitive.isNumber -> primitive.asDouble
            primitive.isString -> primitive.asString.trim().toDoubleOrNull()
            else -> null
        }
    }

    private fun JsonObject.optDouble(key: String): Double? =
        get(key).optDouble()

    private fun JsonObject.optInt(key: String): Int? =
        get(key).optDouble()?.toInt()
}
