package com.example.lifeapp.feature.transit.data.remote.ctb

import com.example.lifeapp.feature.transit.data.sync.fetcher.CtbSyncFetcher
import com.example.lifeapp.feature.transit.data.sync.util.RateLimitedExecutor
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CtbJsonParsingTest {

    private val gson = Gson()

    @Test
    fun `company response parses website url cleanly`() {
        val json = """
            {
              "type": "Company",
              "version": "2.0",
              "generated_timestamp": "2026-12-29T00:47:05+08:00",
              "data": {
                "co": "CTB",
                "name_tc": "城巴有限公司",
                "name_en": "Citybus Limited",
                "url": "http://www.citybus.com.hk",
                "data_timestamp": "2026-12-28T05:00:01+08:00"
              }
            }
        """.trimIndent()

        val response = gson.fromJson(json, CtbCompanyResponse::class.java)
        assertEquals("http://www.citybus.com.hk", response.data?.url)
        assertEquals("2026-12-29T00:47:05+08:00", response.generatedTimestamp)
    }

    @Test
    fun `route dto swaps origin and destination for inbound direction`() {
        val json = """
            {
              "data": [
                {
                  "co": "CTB",
                  "route": "1",
                  "orig_tc": "中環 (港澳碼頭)",
                  "orig_en": "Central (Macao Ferry)",
                  "dest_tc": "跑馬地 (上)",
                  "dest_en": "Happy Valley (Upper)",
                  "data_timestamp": "2026-12-28T05:00:02+08:00"
                },
                {
                  "co": "CTB",
                  "route": "N969",
                  "orig_tc": "天水圍市中心",
                  "orig_en": "Tin Shui Wai Town Centre",
                  "dest_tc": "銅鑼灣",
                  "dest_en": "Causeway Bay",
                  "data_timestamp": "2026-12-28T05:00:02+08:00"
                }
              ]
            }
        """.trimIndent()

        val routes = gson.fromJson(json, CtbRouteListResponse::class.java).data.orEmpty()
        val outbound = routes[0].toEntity("O", syncStartAt = 1000L)!!
        val inbound = routes[0].toEntity("I", syncStartAt = 1000L)!!
        val overnight = routes[1].toEntity("O", syncStartAt = 1000L)!!

        assertEquals("CTB", outbound.operatorCode)
        assertEquals("outbound", outbound.apiBound)
        assertEquals("中環 (港澳碼頭)", outbound.origTc)
        assertEquals("跑馬地 (上)", outbound.destTc)
        assertEquals("0001", outbound.sortKey)
        assertFalse(outbound.isOvernight)

        assertEquals("inbound", inbound.apiBound)
        assertEquals("跑馬地 (上)", inbound.origTc)
        assertEquals("中環 (港澳碼頭)", inbound.destTc)

        assertTrue(overnight.isOvernight)
        assertEquals("N0969", overnight.sortKey)
    }

    @Test
    fun `stop response parses string coordinates from live v2 payload`() {
        val json = """
            {
              "type": "Stop",
              "version": "2.0",
              "generated_timestamp": "2026-12-29T00:47:08+08:00",
              "data": {
                "stop": "002737",
                "name_tc": "砵典乍街, 德輔道中",
                "name_en": "Pottinger Street, Des Voeux Road Central",
                "lat": "22.283948002091",
                "long": "114.15630946053",
                "data_timestamp": "2026-12-28T05:00:03+08:00"
              }
            }
        """.trimIndent()

        val entity = gson.fromJson(json, CtbStopResponse::class.java)
            .data?.toEntity(syncStartAt = 2000L)!!

        assertEquals("CTB", entity.operatorCode)
        assertEquals("002737", entity.stopId)
        assertEquals(22.283948002091, entity.lat!!, 0.0000001)
        assertEquals(114.15630946053, entity.lng!!, 0.0000001)
    }

    @Test
    fun `route stop response parses numeric and string seq values`() {
        val json = """
            {
              "data": [
                {"co": "CTB", "route": "1", "dir": "I", "seq": 1, "stop": "002403"},
                {"co": "CTB", "route": "1", "dir": "I", "seq": "2", "stop": "002402"}
              ]
            }
        """.trimIndent()

        val entities = gson.fromJson(json, CtbRouteStopListResponse::class.java)
            .data.orEmpty()
            .mapNotNull { it.toEntity(fallbackRouteNo = "1", fallbackBound = "I", syncStartAt = 3000L) }

        assertEquals(2, entities.size)
        assertEquals("002403", entities[0].stopId)
        assertEquals(1, entities[0].seq)
        assertEquals("002402", entities[1].stopId)
        assertEquals(2, entities[1].seq)
    }

    @Test
    fun `default retry codes cover KMB and CTB transient statuses`() {
        assertEquals(
            setOf(403, 429, 500, 502, 503, 504),
            RateLimitedExecutor.DEFAULT_RETRY_STATUS_CODES
        )
    }

    @Test
    fun `formatFailureDetails sorts entries and truncates overflow`() {
        val sample = mapOf(
            "002345" to "429",
            "001234" to "502",
            "003456" to "empty"
        )
        assertEquals(
            " [001234(502), 002345(429), 003456(empty)]",
            CtbSyncFetcher.formatFailureDetails(sample, maxItems = 25)
        )
        assertEquals(
            " [001234(502), 002345(429), +1 more]",
            CtbSyncFetcher.formatFailureDetails(sample, maxItems = 2)
        )
        assertEquals("", CtbSyncFetcher.formatFailureDetails(emptyMap()))
    }
}
