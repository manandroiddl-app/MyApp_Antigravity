package com.example.lifeapp.feature.transit.data.remote.kmb

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KmbJsonParsingTest {

    private val gson = Gson()

    @Test
    fun `stop list parses mixed number and string coordinates and trims whitespace`() {
        val json = """
            {
              "type": "StopList",
              "version": "1.0",
              "generated_timestamp": "2026-12-28T05:00:10+08:00",
              "data": [
                {
                  "stop": " A3ADFCDF8487ADB9 ",
                  "name_tc": " 中秀茂坪 ",
                  "name_en": " SAU MAU PING (CENTRAL) ",
                  "lat": 22.318856,
                  "long": 114.231353,
                  "data_timestamp": "2026-12-28T05:00:00+08:00"
                },
                {
                  "stop": "6F106FD26B684372",
                  "name_tc": "秀安樓",
                  "name_en": "SAU ON HOUSE",
                  "lat": "22.316738",
                  "long": "114.233354",
                  "data_timestamp": "2026-12-28T05:00:00+08:00"
                }
              ]
            }
        """.trimIndent()

        val response = gson.fromJson(json, KmbStopListResponse::class.java)
        val entities = response.data.orEmpty().mapNotNull { it.toEntity(syncStartAt = 1000L) }

        assertEquals(2, entities.size)
        assertEquals("A3ADFCDF8487ADB9", entities[0].stopId)
        assertEquals("中秀茂坪", entities[0].nameTc)
        assertEquals("SAU MAU PING (CENTRAL)", entities[0].nameEn)
        assertEquals(22.318856, entities[0].lat!!, 0.000001)
        assertEquals(114.231353, entities[0].lng!!, 0.000001)

        assertEquals("6F106FD26B684372", entities[1].stopId)
        assertEquals(22.316738, entities[1].lat!!, 0.000001)
        assertEquals(114.233354, entities[1].lng!!, 0.000001)
    }

    @Test
    fun `route dto maps apiBound and overnight flag correctly`() {
        val json = """
            {
              "data": [
                {
                  "co": "KMB",
                  "route": "74B",
                  "bound": "O",
                  "service_type": "1",
                  "orig_en": "KOWLOON BAY",
                  "orig_tc": "九龍灣",
                  "dest_en": "TAI PO CENTRAL",
                  "dest_tc": "大埔中心",
                  "data_timestamp": "2026-12-28T05:00:00+08:00"
                },
                {
                  "co": "KMB",
                  "route": "N241",
                  "bound": "I",
                  "service_type": "1",
                  "orig_en": "TSING YI",
                  "orig_tc": "青衣",
                  "dest_en": "HUNG HOM",
                  "dest_tc": "紅磡",
                  "data_timestamp": "2026-12-28T05:00:00+08:00"
                }
              ]
            }
        """.trimIndent()

        val entities = gson.fromJson(json, KmbRouteListResponse::class.java)
            .data.orEmpty()
            .mapNotNull { it.toEntity(syncStartAt = 2000L) }

        assertEquals(2, entities.size)
        assertEquals("outbound", entities[0].apiBound)
        assertFalse(entities[0].isOvernight)
        assertEquals("0074B", entities[0].sortKey)

        assertEquals("inbound", entities[1].apiBound)
        assertTrue(entities[1].isOvernight)
        assertEquals("N0241", entities[1].sortKey)
    }

    @Test
    fun `route stop dto handles numeric and string seq and skips invalid rows`() {
        val json = """
            {
              "data": [
                {
                  "co": "KMB",
                  "route": "1A",
                  "bound": "O",
                  "service_type": "1",
                  "seq": 1,
                  "stop": " A3ADFCDF8487ADB9 ",
                  "data_timestamp": "2026-12-28T05:00:00+08:00"
                },
                {
                  "co": "KMB",
                  "route": "1A",
                  "bound": "O",
                  "service_type": "1",
                  "seq": "2",
                  "stop": "DCFF4041D0C0ACF8"
                },
                {
                  "co": "KMB",
                  "route": "1A",
                  "bound": "O",
                  "service_type": "1",
                  "seq": null,
                  "stop": "DCFF4041D0C0ACF8"
                }
              ]
            }
        """.trimIndent()

        val entities = gson.fromJson(json, KmbRouteStopListResponse::class.java)
            .data.orEmpty()
            .mapNotNull { it.toEntity(syncStartAt = 3000L) }

        assertEquals(2, entities.size)
        assertEquals(1, entities[0].seq)
        assertEquals("A3ADFCDF8487ADB9", entities[0].stopId)
        assertNotNull(entities[0].sourceTimestamp)
        assertEquals(2, entities[1].seq)
        assertNull(entities[1].sourceTimestamp)
    }
}
