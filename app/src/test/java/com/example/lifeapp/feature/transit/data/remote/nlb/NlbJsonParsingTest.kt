package com.example.lifeapp.feature.transit.data.remote.nlb

import com.example.lifeapp.feature.transit.data.sync.fetcher.NlbSyncFetcher
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NlbJsonParsingTest {

    private val gson = Gson()

    @Test
    fun `route list parses string and numeric ids, flags, and splits endpoints`() {
        val json = """
            {
              "routes": [
                {
                  "routeId": "2",
                  "routeNo": "1",
                  "routeName_c": "大澳 > 梅窩碼頭",
                  "routeName_s": "大澳 > 梅窝码头",
                  "routeName_e": "Tai O > Mui Wo Ferry Pier",
                  "overnightRoute": 0,
                  "specialRoute": 0
                },
                {
                  "routeId": 32,
                  "routeNo": "N35",
                  "routeName_c": "梅窩碼頭 ＞ 港珠澳大橋香港口岸",
                  "routeName_e": "Mui Wo Ferry Pier > HZMB HK Port",
                  "overnightRoute": "1",
                  "specialRoute": "1"
                }
              ]
            }
        """.trimIndent()

        val routes = gson.fromJson(json, NlbRouteListResponse::class.java).routes.orEmpty()
        assertEquals(2, routes.size)

        val first = routes[0].toEntity(syncStartAt = 1000L)!!
        assertEquals("NLB", first.operatorCode)
        assertEquals("1", first.routeNo)
        assertEquals("O", first.bound)
        assertEquals("2", first.serviceType)
        assertEquals("2", first.apiRouteId)
        assertNull(first.apiBound)
        assertEquals("大澳", first.origTc)
        assertEquals("梅窩碼頭", first.destTc)
        assertEquals("Tai O", first.origEn)
        assertEquals("Mui Wo Ferry Pier", first.destEn)
        assertEquals("大澳 > 梅窩碼頭", first.descTc)
        assertEquals("0001", first.sortKey)
        assertFalse(first.isOvernight)
        assertFalse(first.isSpecial)

        val second = routes[1].toEntity(syncStartAt = 1000L)!!
        assertEquals("32", second.serviceType)
        assertEquals("32", second.apiRouteId)
        assertEquals("N35", second.routeNo)
        assertEquals("梅窩碼頭", second.origTc)
        assertEquals("港珠澳大橋香港口岸", second.destTc)
        assertTrue(second.isOvernight)
        assertTrue(second.isSpecial)
    }

    @Test
    fun `splitRouteEndpoints handles missing separator gracefully`() {
        val (orig, dest) = NlbRouteDto.splitRouteEndpoints("昂坪循環線")
        assertEquals("昂坪循環線", orig)
        assertEquals("昂坪循環線", dest)
    }

    @Test
    fun `stop list parses string coordinates, fares, and observe-only flag`() {
        val json = """
            {
              "stops": [
                {
                  "stopId": "117",
                  "stopName_c": "機場(客運大樓)",
                  "stopName_s": "机场(客运大楼)",
                  "stopName_e": "Airport (Passenger Terminal Building)",
                  "stopLocation_c": "暢達路",
                  "stopLocation_s": "畅达路",
                  "stopLocation_e": "Cheong Tat Road",
                  "latitude": "22.31456900",
                  "longitude": "113.93661000",
                  "fare": "15.0",
                  "fareHoliday": "25.0",
                  "someDepartureObserveOnly": 0
                },
                {
                  "stopId": 118,
                  "stopName_c": "東涌纜車站",
                  "stopName_e": "Tung Chung Cable Car Terminal",
                  "stopLocation_c": "達東路",
                  "stopLocation_e": "Tat Tung Road",
                  "latitude": 22.2895,
                  "longitude": 113.9398,
                  "fare": 11.8,
                  "fareHoliday": 19.6,
                  "someDepartureObserveOnly": "1"
                }
              ]
            }
        """.trimIndent()

        val stops = gson.fromJson(json, NlbStopListResponse::class.java).stops.orEmpty()
        assertEquals(2, stops.size)

        val stopEntity = stops[0].toStopEntity(syncStartAt = 2000L)!!
        assertEquals("NLB", stopEntity.operatorCode)
        assertEquals("117", stopEntity.stopId)
        assertEquals("機場(客運大樓)", stopEntity.nameTc)
        assertEquals("暢達路", stopEntity.locationTc)
        assertEquals("Cheong Tat Road", stopEntity.locationEn)
        assertEquals(22.314569, stopEntity.lat!!, 0.000001)
        assertEquals(113.93661, stopEntity.lng!!, 0.000001)

        val routeStop1 = stops[0].toRouteStopEntity(
            routeNo = "A35",
            routeId = "32",
            seq = 1,
            syncStartAt = 2000L
        )!!
        assertEquals("NLB", routeStop1.operatorCode)
        assertEquals("A35", routeStop1.routeNo)
        assertEquals("O", routeStop1.bound)
        assertEquals("32", routeStop1.serviceType)
        assertEquals(1, routeStop1.seq)
        assertEquals("117", routeStop1.stopId)
        assertEquals(15.0, routeStop1.fareWeekday!!, 0.0001)
        assertEquals(25.0, routeStop1.fareHoliday!!, 0.0001)
        assertFalse(routeStop1.observeOnly)

        val routeStop2 = stops[1].toRouteStopEntity(
            routeNo = "A35",
            routeId = "32",
            seq = 2,
            syncStartAt = 2000L
        )!!
        assertEquals("118", routeStop2.stopId)
        assertEquals(2, routeStop2.seq)
        assertEquals(11.8, routeStop2.fareWeekday!!, 0.0001)
        assertEquals(19.6, routeStop2.fareHoliday!!, 0.0001)
        assertTrue(routeStop2.observeOnly)
    }

    @Test
    fun `formatFailureDetails sorts entries and truncates overflow`() {
        val sample = mapOf(
            "32" to "429",
            "2" to "502",
            "15" to "IOException"
        )
        assertEquals(
            " [15(IOException), 2(502), 32(429)]",
            NlbSyncFetcher.formatFailureDetails(sample, maxItems = 25)
        )
        assertEquals(
            " [15(IOException), 2(502), +1 more]",
            NlbSyncFetcher.formatFailureDetails(sample, maxItems = 2)
        )
    }
}
