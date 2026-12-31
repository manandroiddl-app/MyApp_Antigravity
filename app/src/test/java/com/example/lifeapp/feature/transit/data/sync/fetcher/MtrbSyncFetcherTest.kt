package com.example.lifeapp.feature.transit.data.sync.fetcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MtrbSyncFetcherTest {

    @Test
    fun `parseRoutesCsv emits bidirectional routes with swapped orig dest and line refs`() {
        val csv = """
            ROUTE_ID,ROUTE_NAME_CHI,ROUTE_NAME_ENG,IS_CIRCULAR,LINE_UP,LINE_DOWN,REFERENCE_ID
            K12,大埔墟站至八號花園,Tai Po Market Station to Eightland Garden,0,K12_EG,K12_TPMS,K12
        """.trimIndent()

        val routes = MtrbSyncFetcher.parseRoutesCsv(
            rawCsv = csv,
            syncStartAt = 1000L,
            sourceTimestamp = "Mon, 01 Dec 2026 00:00:00 GMT"
        )

        assertEquals(2, routes.size)
        val out = routes.first { it.bound == "O" }
        assertEquals("MTRB", out.operatorCode)
        assertEquals("K12", out.routeNo)
        assertEquals("K12", out.serviceType)
        assertEquals("BUS", out.mode)
        assertEquals("K12", out.apiRouteId)
        assertEquals("UP", out.apiBound)
        assertEquals("K12_EG", out.lineRef)
        assertEquals("大埔墟站", out.origTc)
        assertEquals("八號花園", out.destTc)
        assertEquals("Tai Po Market Station", out.origEn)
        assertEquals("Eightland Garden", out.destEn)
        assertFalse(out.isCircular)
        assertFalse(out.isSpecial)
        assertEquals("K0012", out.sortKey)
        assertEquals("Mon, 01 Dec 2026 00:00:00 GMT", out.sourceTimestamp)

        val inbound = routes.first { it.bound == "I" }
        assertEquals("DOWN", inbound.apiBound)
        assertEquals("K12_TPMS", inbound.lineRef)
        assertEquals("八號花園", inbound.origTc)
        assertEquals("大埔墟站", inbound.destTc)
        assertEquals("Eightland Garden", inbound.origEn)
        assertEquals("Tai Po Market Station", inbound.destEn)
    }

    @Test
    fun `parseRoutesCsv handles special reference ids circular suffix and trailing whitespace`() {
        val csv = "\uFEFF" + """
            ROUTE_ID,ROUTE_NAME_CHI,ROUTE_NAME_ENG,IS_CIRCULAR,LINE_UP,LINE_DOWN,REFERENCE_ID
            K66,朗屏至大棠黃泥墩村,Long Ping to Tai Tong Wong Nai Tun Tsuen,0,K66_TTWNTT,K66_LP,K66
            K66,大棠黃泥墩村至朗屏邨悅屏樓 ,"Tai Tong Wong Nai Tun Tsuen to Yuet Ping House, Long Ping Estate ",0,K66_TT_YPH,,K66-1
            K54,和田邨至屯門市中心(循環線),Wo Tin Estate to Tuen Mun Town Centre (Circular),1,K54_CIR,,K54
            K75P,洪水橋巴士廠至天瑞,Hung Shui Kiu Bus Depot to Tin Shui,0,K75P_HSKBD_TS,,K75P1
        """.trimIndent()

        val routes = MtrbSyncFetcher.parseRoutesCsv(csv, syncStartAt = 2000L)

        // K66 main (O+I) + K66-1 (O) + K54 (O) + K75P1 (O) = 5 rows
        assertEquals(5, routes.size)
        val special = routes.first { it.serviceType == "K66-1" }
        assertTrue(special.isSpecial)
        assertEquals("朗屏邨悅屏樓", special.destTc)
        assertEquals("Yuet Ping House, Long Ping Estate", special.destEn)
        assertEquals("K66_TT_YPH", special.lineRef)

        val circular = routes.first { it.routeNo == "K54" }
        assertTrue(circular.isCircular)
        assertFalse(circular.isSpecial)
        assertEquals("屯門市中心", circular.destTc)
        assertEquals("Tuen Mun Town Centre", circular.destEn)
        assertEquals("和田邨至屯門市中心(循環線)", circular.descTc)

        val k75p1 = routes.first { it.serviceType == "K75P1" }
        assertTrue(k75p1.isSpecial)
        assertEquals("K75P", k75p1.routeNo)
    }

    @Test
    fun `parseStopsCsv prefers main route canonical name and records variant override`() {
        val csv = """
            ROUTE_ID,DIRECTION,STATION_SEQNO,STATION_ID,STATION_LATITUDE,STATION_LONGITUDE,STATION_NAME_CHI,STATION_NAME_ENG,REFERENCE_ID
            K51,O,1,K51-U050,22.410247,113.978583,港鐵兆康站 (南),MTR Siu Hong Station (South),K51-1
            K51,O,5,K51-U050,22.410247,113.978583,港鐵兆康站 (南) (輕鐵兆康站),MTR Siu Hong Station (South) (LR Siu Hong Stop),K51
            K73,I,5,K73-D050,22.448000,114.022000,朗屏邨珠屏樓,Chu Ping House,K73
            K73,I,7,K73-D070,22.450781,114.022929,朗屏 (巴士總站),Long Ping (Bus Terminus),K73
        """.trimIndent()

        val parsed = MtrbSyncFetcher.parseStopsCsv(
            rawCsv = csv,
            syncStartAt = 3000L,
            sourceTimestamp = "Tue, 02 Dec 2026 00:00:00 GMT"
        )

        assertEquals(3, parsed.stops.size)
        val siuHong = parsed.stops.first { it.stopId == "K51-U050" }
        assertEquals("港鐵兆康站 (南) (輕鐵兆康站)", siuHong.nameTc)
        assertEquals("MTR Siu Hong Station (South) (LR Siu Hong Stop)", siuHong.nameEn)
        assertEquals(22.410247, siuHong.lat!!, 1e-6)
        assertEquals(113.978583, siuHong.lng!!, 1e-6)
        assertTrue(siuHong.enabled)

        assertEquals(4, parsed.routeStops.size)
        val variantStop = parsed.routeStops.first { it.serviceType == "K51-1" }
        assertEquals("港鐵兆康站 (南)", variantStop.stopNameOverrideTc)
        assertEquals("MTR Siu Hong Station (South)", variantStop.stopNameOverrideEn)

        val mainStop = parsed.routeStops.first { it.serviceType == "K51" }
        assertNull(mainStop.stopNameOverrideTc)
        assertNull(mainStop.stopNameOverrideEn)

        // Non-contiguous seqno (5 -> 7 on K73 I) preserved verbatim.
        val k73Seqs = parsed.routeStops.filter { it.routeNo == "K73" }.map { it.seq }
        assertEquals(listOf(5, 7), k73Seqs)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `parseRoutesCsv rejects missing headers`() {
        MtrbSyncFetcher.parseRoutesCsv(
            rawCsv = "WRONG,HEADER\n1,2",
            syncStartAt = 1000L
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `parseStopsCsv rejects empty data rows`() {
        val headerOnly = "ROUTE_ID,DIRECTION,STATION_SEQNO,STATION_ID,STATION_LATITUDE,STATION_LONGITUDE,STATION_NAME_CHI,STATION_NAME_ENG,REFERENCE_ID"
        MtrbSyncFetcher.parseStopsCsv(
            rawCsv = headerOnly,
            syncStartAt = 1000L
        )
    }
}
