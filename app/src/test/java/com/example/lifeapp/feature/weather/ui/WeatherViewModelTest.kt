package com.example.lifeapp.feature.weather.ui

import com.example.lifeapp.core.cache.GenericCacheDao
import com.example.lifeapp.core.cache.GenericCacheEntity
import com.example.lifeapp.feature.weather.data.api.HkoApiService
import com.example.lifeapp.feature.weather.data.repository.WeatherRepository
import com.google.gson.Gson
import com.google.gson.JsonElement
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class WeatherViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val gson = Gson()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun json(raw: String): JsonElement = gson.fromJson(raw, JsonElement::class.java)

    private fun createRepository(
        api: HkoApiService = FakeHkoApiService(),
        cacheDao: GenericCacheDao = FakeCacheDao()
    ): WeatherRepository {
        return WeatherRepository(api, cacheDao, gson).apply {
            ioDispatcher = testDispatcher
            computeDispatcher = testDispatcher
        }
    }

    @Test
    fun `loadRoomCache ignores cache with blank updateTime`() = runTest(testDispatcher) {
        val cacheDao = FakeCacheDao(
            GenericCacheEntity(
                cacheKey = "WEATHER_UI_CACHE",
                jsonContent = """{"updateTime":"","todayForecast":"stale"}"""
            )
        )
        val viewModel = WeatherViewModel(createRepository(cacheDao = cacheDao))

        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isLoading)
        assertEquals("", viewModel.uiState.value.updateTime)
    }

    @Test
    fun `loadRoomCache restores valid legacy cache JSON with fallback humidity`() = runTest(testDispatcher) {
        val cacheDao = FakeCacheDao(
            GenericCacheEntity(
                cacheKey = "WEATHER_UI_CACHE",
                jsonContent = """
                    {
                      "updateTime":"20261219 09:00:00",
                      "todayForecast":"大致多雲",
                      "districtTemperatures":[{"placeTc":"沙田","placeEn":"Sha Tin","tempValue":24,"humidityValue":72}]
                    }
                """.trimIndent()
            )
        )
        val viewModel = WeatherViewModel(createRepository(cacheDao = cacheDao))

        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals("20261219 09:00:00", viewModel.uiState.value.updateTime)
        assertEquals("大致多雲", viewModel.uiState.value.todayForecast)
        assertEquals(72, viewModel.uiState.value.humidityValue)
    }

    @Test
    fun `silent refresh failure does not expose errorMessage`() = runTest(testDispatcher) {
        val viewModel = WeatherViewModel(createRepository())
        advanceUntilIdle()

        viewModel.loadWeatherData(isSilent = true)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.errorMessage)
        assertFalse(viewModel.uiState.value.isRefreshing)
    }

    @Test
    fun `manual refresh failure exposes errorMessage`() = runTest(testDispatcher) {
        val viewModel = WeatherViewModel(createRepository())
        advanceUntilIdle()

        viewModel.refresh()
        advanceUntilIdle()

        assertNotNull(viewModel.uiState.value.errorMessage)
        assertFalse(viewModel.uiState.value.isLoading)
        assertFalse(viewModel.uiState.value.isRefreshing)
    }

    @Test
    fun `promoting silent fetch to manual refresh shows spinner and error on failure`() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val api = FakeHkoApiService(
            realtime = {
                gate.await()
                throw IOException("offline")
            },
            today = {
                gate.await()
                throw IOException("offline")
            },
            nineDay = {
                gate.await()
                throw IOException("offline")
            }
        )
        val viewModel = WeatherViewModel(createRepository(api = api))
        advanceUntilIdle()

        viewModel.loadWeatherData(isSilent = true)
        testDispatcher.scheduler.runCurrent()
        assertFalse(viewModel.uiState.value.isRefreshing)

        viewModel.refresh()
        assertTrue(viewModel.uiState.value.isRefreshing)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isRefreshing)
        assertNotNull(viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `toggleTemperatureMode is preserved across successful refresh`() = runTest(testDispatcher) {
        val api = FakeHkoApiService(
            realtime = { json("""{"humidity":{"data":[{"value":75}]},"uvindex":"","temperature":{"data":[{"place":"沙田","value":25}]},"rainfall":{"data":[]}}""") },
            today = { json("""{"forecastDesc":"晴朗"}""") },
            nineDay = { json("""{"weatherForecast":[]}""") }
        )
        val viewModel = WeatherViewModel(createRepository(api = api))
        advanceUntilIdle()

        viewModel.toggleTemperatureMode()
        assertTrue(viewModel.uiState.value.isApparentTempMode)

        viewModel.refresh()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isApparentTempMode)
        assertEquals("晴朗", viewModel.uiState.value.todayForecast)
    }

    private class FakeCacheDao(
        private var stored: GenericCacheEntity? = null
    ) : GenericCacheDao {
        override suspend fun getCache(key: String): GenericCacheEntity? = stored
        override suspend fun saveCache(cache: GenericCacheEntity) {
            stored = cache
        }
        override suspend fun deleteCache(key: String) {
            if (stored?.cacheKey == key) stored = null
        }
        override suspend fun clearAll() {
            stored = null
        }
        override suspend fun getLastUpdated(key: String): Long? =
            stored?.takeIf { it.cacheKey == key }?.lastUpdated
    }

    private class FakeHkoApiService(
        private val realtime: suspend () -> JsonElement = { throw IOException("offline") },
        private val today: suspend () -> JsonElement = { throw IOException("offline") },
        private val nineDay: suspend () -> JsonElement = { throw IOException("offline") }
    ) : HkoApiService {
        override suspend fun getWarningSummaryRaw(dataType: String, lang: String): JsonElement = throw IOException("offline")
        override suspend fun getSpecialWeatherTipsRaw(dataType: String, lang: String): JsonElement = throw IOException("offline")
        override suspend fun getWarningInfoRaw(dataType: String, lang: String): JsonElement = throw IOException("offline")
        override suspend fun getRealtimeWeatherRaw(dataType: String, lang: String): JsonElement = realtime()
        override suspend fun getTodayForecastRaw(dataType: String, lang: String): JsonElement = today()
        override suspend fun getNineDayForecastRaw(dataType: String, lang: String): JsonElement = nineDay()
        override suspend fun getRegionalWindCsv(): ResponseBody = "".toResponseBody("text/csv".toMediaType())
        override suspend fun getHeatStressWarningRaw(lang: String): JsonElement = throw IOException("offline")
    }
}
