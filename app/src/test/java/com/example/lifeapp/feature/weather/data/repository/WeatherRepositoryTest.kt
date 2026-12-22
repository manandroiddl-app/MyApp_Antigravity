package com.example.lifeapp.feature.weather.data.repository

import com.example.lifeapp.core.cache.GenericCacheDao
import com.example.lifeapp.core.cache.GenericCacheEntity
import com.example.lifeapp.feature.weather.data.api.HkoApiService
import com.example.lifeapp.feature.weather.data.model.WeatherUiState
import com.example.lifeapp.feature.weather.data.model.WeatherWarningItem
import com.google.gson.Gson
import com.google.gson.JsonElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class WeatherRepositoryTest {

    private val gson = Gson()

    private fun json(raw: String): JsonElement = gson.fromJson(raw, JsonElement::class.java)

    @Test
    fun `warnsum filters cancelled warnings and prioritizes WTCPRE8`() = runBlocking {
        val api = FakeHkoApiService(
            realtime = { json("""{"humidity":{"data":[{"value":80}]},"uvindex":"","temperature":{"data":[]},"rainfall":{"data":[]}}""") },
            today = { json("""{"forecastDesc":"多雲"}""") },
            nineDay = { json("""{"weatherForecast":[]}""") },
            warningSum = {
                json(
                    """
                    {
                      "WRAINR": {"name":"紅色暴雨警告信號","code":"WRAINR","actionCode":"CANCEL"},
                      "WTS": {"name":"雷暴警告","code":"WTS","actionCode":"ISSUE"},
                      "WTCPRE8": {"name":"預警八號特別報告","code":"WTCPRE8","actionCode":"issue"}
                    }
                    """.trimIndent()
                )
            },
            warningDetail = {
                json(
                    """
                    {
                      "details": [
                        {"warningStatementCode":"WTS","contents":["雷暴生效中。"]},
                        {"warningStatementCode":"WTCPRE8","contents":["將於兩小時內改發八號信號。"]}
                      ]
                    }
                    """.trimIndent()
                )
            }
        )
        val repo = WeatherRepository(api, FakeCacheDao(), gson)

        val state = repo.fetchWeatherInfo()

        assertEquals(2, state.warningSummary.size)
        assertEquals("WTCPRE8", state.warningSummary[0].code)
        assertEquals("WTS", state.warningSummary[1].code)
        assertEquals("雷暴生效中。", state.warningSummary[1].details)
        assertEquals(WeatherWarningItem.SOURCE_WARNSUM, state.warningSummary[0].source)
    }

    @Test
    fun `hsww null and cancel are ignored without error, active hsww is added`() = runBlocking {
        val nullApi = FakeHkoApiService(
            realtime = { json("""{"humidity":{"data":[{"value":70}]},"uvindex":"","temperature":{"data":[]},"rainfall":{"data":[]}}""") },
            today = { json("""{"forecastDesc":"晴"}""") },
            nineDay = { json("""{"weatherForecast":[]}""") },
            hsww = { json("""{"hsww":null}""") }
        )
        val cancelApi = FakeHkoApiService(
            realtime = { json("""{"humidity":{"data":[{"value":70}]},"uvindex":"","temperature":{"data":[]},"rainfall":{"data":[]}}""") },
            today = { json("""{"forecastDesc":"晴"}""") },
            nineDay = { json("""{"weatherForecast":[]}""") },
            hsww = { json("""{"hsww":{"actionCode":"cancel","warningLevel":"AMBER"}}""") }
        )
        val activeApi = FakeHkoApiService(
            realtime = { json("""{"humidity":{"data":[{"value":70}]},"uvindex":"","temperature":{"data":[]},"rainfall":{"data":[]}}""") },
            today = { json("""{"forecastDesc":"酷熱"}""") },
            nineDay = { json("""{"weatherForecast":[]}""") },
            hsww = { json("""{"hsww":{"actionCode":"ISSUE","warningLevel":"red","issueTime":"12:00","desc":"暑熱壓力高"}}""") }
        )

        assertTrue(WeatherRepository(nullApi, FakeCacheDao(), gson).fetchWeatherInfo().warningSummary.isEmpty())
        assertTrue(WeatherRepository(cancelApi, FakeCacheDao(), gson).fetchWeatherInfo().warningSummary.isEmpty())

        val activeState = WeatherRepository(activeApi, FakeCacheDao(), gson).fetchWeatherInfo()
        assertEquals(1, activeState.warningSummary.size)
        assertEquals("WHSWW_RED", activeState.warningSummary[0].code)
        assertEquals("暑熱壓力高", activeState.warningSummary[0].details)
        assertEquals(WeatherWarningItem.SOURCE_HSWW, activeState.warningSummary[0].source)
    }

    @Test
    fun `uvindex empty string and JsonNull fields in today forecast do not discard data`() = runBlocking {
        val api = FakeHkoApiService(
            realtime = {
                json(
                    """
                    {
                      "humidity":{"data":[{"value":75},{"value":85}]},
                      "uvindex":"",
                      "temperature":{"data":[{"place":"沙田","value":26.4}]},
                      "rainfall":{"data":[{"place":"沙田區","max":5}]}
                    }
                    """.trimIndent()
                )
            },
            today = {
                json(
                    """
                    {
                      "forecastDesc":null,
                      "generalSituation":null,
                      "outlook":"未來兩日有雨。",
                      "tcInfo":null,
                      "fireDangerWarning":null
                    }
                    """.trimIndent()
                )
            },
            nineDay = {
                json(
                    """
                    {
                      "weatherForecast":[
                        {"forecastDate":"20261220","week":"星期日","forecastWeather":"晴","forecastMaxtemp":{"value":25},"forecastMintemp":{"value":18},"forecastMinrh":{"value":60},"forecastMaxrh":{"value":80},"ForecastIcon":50,"PSR":"低"},
                        {"forecastDate":null,"forecastMaxtemp":"bad"},
                        {"forecastDate":"20261221","week":"星期一","forecastWeather":"有雨","forecastMaxtemp":{"value":22},"forecastMintemp":{"value":17},"forecastMinrh":{"value":70},"forecastMaxrh":{"value":95},"ForecastIcon":62,"PSR":"高"}
                      ]
                    }
                    """.trimIndent()
                )
            }
        )
        val repo = WeatherRepository(api, FakeCacheDao(), gson)

        val state = repo.fetchWeatherInfo()

        assertNull(state.errorMessage)
        assertEquals(80, state.humidityValue)
        assertEquals("0", state.uvIndexInfo?.value)
        assertEquals("低・夜間或未有數據", state.uvIndexInfo?.desc)
        assertEquals("暫無天氣預報詳情。", state.todayForecast)
        assertEquals("未來兩日有雨。", state.outlook)
        assertEquals(1, state.districtTemperatures.size)
        assertEquals(26, state.districtTemperatures[0].tempValue)
        assertEquals(2, state.nineDayForecast.size)
        assertEquals("20261220", state.nineDayForecast[0].forecastDate)
        assertEquals("20261221", state.nineDayForecast[1].forecastDate)
    }

    @Test
    fun `partial failure preserves failed warning source, details, and previous updateTime`() = runBlocking {
        val previous = WeatherUiState(
            isLoading = false,
            updateTime = "20261219 10:00:00",
            warningSummary = listOf(
                WeatherWarningItem(
                    code = "TC8NE",
                    name = "八號東北烈風或暴風信號",
                    details = "現正生效詳情",
                    source = WeatherWarningItem.SOURCE_WARNSUM
                ),
                WeatherWarningItem(
                    code = "SWT",
                    name = "特別天氣提示",
                    details = "舊提示",
                    detailsList = listOf("舊提示"),
                    source = WeatherWarningItem.SOURCE_SWT
                )
            )
        )
        val api = FakeHkoApiService(
            realtime = { json("""{"humidity":{"data":[{"value":90}]},"uvindex":"","temperature":{"data":[]},"rainfall":{"data":[]}}""") },
            today = { json("""{"forecastDesc":"狂風大驟雨"}""") },
            nineDay = { throw IOException("timeout") },
            warningSum = { throw IOException("timeout") },
            warningDetail = { throw IOException("timeout") },
            swt = { json("""{"swt":[]}""") },
            hsww = { json("""{}""") }
        )

        val state = WeatherRepository(api, FakeCacheDao(), gson).fetchWeatherInfo(previousState = previous)

        assertEquals("20261219 10:00:00", state.updateTime)
        assertEquals(1, state.warningSummary.size)
        assertEquals("TC8NE", state.warningSummary[0].code)
        assertEquals("現正生效詳情", state.warningSummary[0].details)
    }

    @Test
    fun `parseWindCsv handles BOM, quoted commas, reordered headers, and skips non-numeric values`() {
        val csv = "\uFEFF" + """
            日期時間,10分鐘平均風速（公里/小時）,備註,自動氣象站
            202612191000,14.5,"normal, ok",沙田
            202612191000,N/A,"missing",大埔
            202612191000,45.0,"gusty",大帽山
            202612191000,10.0,"calm",將軍澳
        """.trimIndent()

        val repo = WeatherRepository(FakeHkoApiService(), FakeCacheDao(), gson)
        val map = repo.parseWindCsv(csv)

        assertEquals(3, map.size)
        assertEquals(14.5, map["沙田"]!!, 0.001)
        assertNull(map["大埔"])
        assertEquals(45.0, map["大帽山"]!!, 0.001)
        assertEquals(10.0, map["將軍澳"]!!, 0.001)

        // Fallback average for unmatched station should exclude high-altitude stations (大帽山).
        val fallbackWind = repo.findWindSpeedForPlace("香港天文台", map)
        assertEquals(12.25, fallbackWind, 0.001)
    }

    @Test
    fun `all core endpoints failing returns error without saving cache`() = runBlocking {
        val cacheDao = FakeCacheDao()
        val api = FakeHkoApiService(
            realtime = { throw IOException("offline") },
            today = { throw IOException("offline") },
            nineDay = { throw IOException("offline") }
        )

        val state = WeatherRepository(api, cacheDao, gson).fetchWeatherInfo()

        assertEquals("", state.updateTime)
        assertNotNull(state.errorMessage)
        assertNull(cacheDao.saved)
    }

    @Test(expected = CancellationException::class)
    fun `cancellation exception is rethrown instead of swallowed`() = runBlocking {
        val api = FakeHkoApiService(
            realtime = { throw CancellationException("cancelled") },
            today = { json("""{"forecastDesc":"晴"}""") },
            nineDay = { json("""{"weatherForecast":[]}""") }
        )

        WeatherRepository(api, FakeCacheDao(), gson).fetchWeatherInfo()
        Unit
    }

    private class FakeCacheDao : GenericCacheDao {
        var saved: GenericCacheEntity? = null

        override suspend fun getCache(key: String): GenericCacheEntity? = saved

        override suspend fun saveCache(cache: GenericCacheEntity) {
            saved = cache
        }

        override suspend fun deleteCache(key: String) {
            if (saved?.cacheKey == key) saved = null
        }

        override suspend fun clearAll() {
            saved = null
        }

        override suspend fun getLastUpdated(key: String): Long? =
            saved?.takeIf { it.cacheKey == key }?.lastUpdated
    }

    private class FakeHkoApiService(
        private val realtime: suspend () -> JsonElement = { throw IOException("unused") },
        private val today: suspend () -> JsonElement = { throw IOException("unused") },
        private val nineDay: suspend () -> JsonElement = { throw IOException("unused") },
        private val warningSum: suspend () -> JsonElement = { throw IOException("unused") },
        private val warningDetail: suspend () -> JsonElement = { throw IOException("unused") },
        private val swt: suspend () -> JsonElement = { throw IOException("unused") },
        private val hsww: suspend () -> JsonElement = { throw IOException("unused") },
        private val windCsv: suspend () -> ResponseBody = { "".toResponseBody("text/csv".toMediaType()) }
    ) : HkoApiService {
        override suspend fun getWarningSummaryRaw(dataType: String, lang: String): JsonElement = warningSum()
        override suspend fun getSpecialWeatherTipsRaw(dataType: String, lang: String): JsonElement = swt()
        override suspend fun getWarningInfoRaw(dataType: String, lang: String): JsonElement = warningDetail()
        override suspend fun getRealtimeWeatherRaw(dataType: String, lang: String): JsonElement = realtime()
        override suspend fun getTodayForecastRaw(dataType: String, lang: String): JsonElement = today()
        override suspend fun getNineDayForecastRaw(dataType: String, lang: String): JsonElement = nineDay()
        override suspend fun getRegionalWindCsv(): ResponseBody = windCsv()
        override suspend fun getHeatStressWarningRaw(lang: String): JsonElement = hsww()
    }
}
