package com.example.lifeapp.feature.transit.data.sync.fetcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrtSyncFetcherTest {

    @Test
    fun `parseCsv preserves duplicate stop ids within a route direction via seq`() {
        val csv = "\uFEFF" + """
            Line Code,Direction,Stop Code,Stop ID,Chinese Name,English Name,Sequence
            507,2,TNK,140,田景,Tin King,1
            507,2,TNK,140,田景,Tin King,2
            507,2,LEK,150,良景,Leung King,3
            507,2,FEP,1,屯門碼頭,Tuen Mun Ferry Pier,4
            751,1,YAO,275,友愛,Yau Oi,1
            751,1,TYA,550,天逸,Tin Yat,23
            751,1,TYA,550,天逸,Tin Yat,24
            761P,2,YLL,600,元朗,Yuen Long,1
            761P,2,TYA,550,天逸,Tin Yat,14
            761P,2,TYA,550,天逸,Tin Yat,15
        """.trimIndent()

        val parsed = LrtSyncFetcher.parseCsv(
            rawCsv = csv,
            syncStartAt = 1000L,
            sourceTimestamp = "Mon, 01 Dec 2026 00:00:00 GMT"
        )

        assertEquals(3, parsed.routes.size)
        assertEquals(6, parsed.stops.size)
        assertEquals(10, parsed.routeStops.size)

        val route507 = parsed.routes.first { it.routeNo == "507" && it.bound == "2" }
        assertEquals("LRT", route507.operatorCode)
        assertEquals("LIGHT_RAIL", route507.mode)
        assertEquals("1", route507.serviceType)
        assertEquals("507", route507.apiRouteId)
        assertEquals("2", route507.apiBound)
        assertEquals("田景", route507.origTc)
        assertEquals("屯門碼頭", route507.destTc)
        assertEquals("Tin King", route507.origEn)
        assertEquals("Tuen Mun Ferry Pier", route507.destEn)
        assertFalse(route507.isCircular)
        assertFalse(route507.isSpecial)
        assertEquals("0507", route507.sortKey)
        assertEquals("Mon, 01 Dec 2026 00:00:00 GMT", route507.sourceTimestamp)

        val dup507 = parsed.routeStops.filter { it.routeNo == "507" && it.stopId == "140" }
        assertEquals(listOf(1, 2), dup507.map { it.seq })

        val dup751 = parsed.routeStops.filter { it.routeNo == "751" && it.stopId == "550" }
        assertEquals(listOf(23, 24), dup751.map { it.seq })

        val dup761p = parsed.routeStops.filter { it.routeNo == "761P" && it.stopId == "550" }
        assertEquals(listOf(14, 15), dup761p.map { it.seq })

        val yuenLong = parsed.stops.first { it.stopId == "600" }
        assertEquals("YLL", yuenLong.stopCode)
        assertEquals("元朗", yuenLong.nameTc)
        assertEquals("Yuen Long", yuenLong.nameEn)
        assertNull(yuenLong.lat)
        assertNull(yuenLong.lng)
        assertTrue(yuenLong.enabled)
    }

    @Test
    fun `parseCsv flags circular routes 705 and 706 with bilingual descriptions`() {
        val csv = """
            Line Code,Direction,Stop Code,Stop ID,Chinese Name,English Name,Sequence
            705,1,TSL,430,天水圍,Tin Shui Wai,1
            705,1,TWI,500,天榮,Tin Wing,2
            706,1,TSL,430,天水圍,Tin Shui Wai,1
            706,1,TWI,500,天榮,Tin Wing,2
        """.trimIndent()

        val parsed = LrtSyncFetcher.parseCsv(csv, syncStartAt = 2000L)

        val r705 = parsed.routes.first { it.routeNo == "705" }
        assertTrue(r705.isCircular)
        assertEquals("天水圍循環線（逆時針）", r705.descTc)
        assertEquals("Tin Shui Wai Circular (Anti-clockwise)", r705.descEn)

        val r706 = parsed.routes.first { it.routeNo == "706" }
        assertTrue(r706.isCircular)
        assertEquals("天水圍循環線（順時針）", r706.descTc)
        assertEquals("Tin Shui Wai Circular (Clockwise)", r706.descEn)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `parseCsv rejects missing headers`() {
        LrtSyncFetcher.parseCsv("WRONG,HEADER\n1,2", syncStartAt = 1000L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `parseCsv rejects empty data rows`() {
        val headerOnly = "Line Code,Direction,Stop Code,Stop ID,Chinese Name,English Name,Sequence"
        LrtSyncFetcher.parseCsv(headerOnly, syncStartAt = 1000L)
    }
}
