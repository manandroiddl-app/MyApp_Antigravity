package com.example.lifeapp.feature.transit.data.sync.fetcher

import com.example.lifeapp.feature.transit.data.remote.hkkf.HkkfPierDto
import com.example.lifeapp.feature.transit.data.remote.hkkf.HkkfRouteDto
import com.google.gson.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HkkfSyncFetcherTest {

    @Test
    fun `parseRoutes uses origin and destination instead of mismatched route_name`() {
        val raw = listOf(
            HkkfRouteDto(
                routeId = JsonPrimitive(1),
                routeNameEn = "Central<=>Yung Shue Wan", // spec sample mismatch
                routeNameTc = "中環往來索罟灣",
                originEn = "Central",
                originTc = "中環",
                destinationEn = "Sok Kwu Wan",
                destinationTc = "索罟灣"
            )
        )

        val parsed = HkkfSyncFetcher.parseRoutes(raw, syncStartAt = 100L, sourceTimestamp = "ts")
        assertEquals(2, parsed.routes.size)

        val outbound = parsed.routes.first { it.bound == "O" }
        assertEquals("1", outbound.routeNo)
        assertEquals("Central", outbound.origEn)
        assertEquals("Sok Kwu Wan", outbound.destEn)
        assertEquals("outbound", outbound.apiBound)

        val inbound = parsed.routes.first { it.bound == "I" }
        assertEquals("Sok Kwu Wan", inbound.origEn)
        assertEquals("Central", inbound.destEn)
        assertEquals("inbound", inbound.apiBound)

        // Route 1 maps Central Pier 4 (1) <-> Sok Kwu Wan (5)
        assertEquals(4, parsed.routeStops.size)
        assertEquals("1", parsed.routeStops.first { it.bound == "O" && it.seq == 1 }.stopId)
        assertEquals("5", parsed.routeStops.first { it.bound == "O" && it.seq == 2 }.stopId)
        assertEquals("5", parsed.routeStops.first { it.bound == "I" && it.seq == 1 }.stopId)
        assertEquals("1", parsed.routeStops.first { it.bound == "I" && it.seq == 2 }.stopId)
    }

    @Test
    fun `mapPierDto parses numeric pier_id and coordinates`() {
        val dto = HkkfPierDto(
            pierId = JsonPrimitive(3),
            nameTc = "榕樹灣渡輪碼頭",
            nameEn = "Yung Shue Wan Pier",
            lat = JsonPrimitive(22.22652),
            lng = JsonPrimitive("114.109105")
        )
        val stop = HkkfSyncFetcher.mapPierDto(dto, fallbackPierId = "3", syncStartAt = 50L, sourceTimestamp = null)
        assertNotNull(stop)
        assertEquals("3", stop!!.stopId)
        assertEquals("FERRY", stop.mode)
        assertEquals(22.22652, stop.lat!!, 0.00001)
        assertEquals(114.109105, stop.lng!!, 0.00001)
    }

    @Test
    fun `cleanRemarkHtml strips broken style prefixes, span tags, and nbsp`() {
        val raw = """ rgb(0, 0, 0); background-color: rgb(244, 244, 244);">Remarks:</span><span style="color: rgb(0, 0, 0);">^&nbsp;&nbsp;Last sailing</span><span style="color: rgb(0, 0, 0);">#&nbsp;Onward to HLC</span>"""
        val cleaned = HkkfSyncFetcher.cleanRemarkHtml(raw)
        assertEquals("^ Last sailing\n# Onward to HLC", cleaned)
    }

    @Test
    fun `parseTimetableCsv handles python list literal, empty element, and triangle symbol normalization`() {
        val csv = """
            route id/航綫,direction/方向,origin_en,出發碼頭,出发码头,destination_en,目的地碼頭,目的地码头,remarks_en,附註,附注,Monday to Saturday/星期一至星期六,Sunday and Public Holidays/星期日及公眾假期
            3,outbound,Central,中環,中环,Peng Chau,坪洲,坪洲," rgb(0, 0, 0);"">Remarks:</span><span style=""color: rgb(0, 0, 0);"">^ Last Sailing</span><span style=""color: rgb(0, 0, 0);"">▲ Only small freight</span><span style=""color: rgb(0, 0, 0);""># Onward to HLC</span>","</span><span style=""color: rgb(0, 0, 0);"">^ 尾班船</span><span style=""color: rgb(0, 0, 0);"">▲ 少量貨物</span><span style=""color: rgb(0, 0, 0);""># 續往喜靈洲</span>","^ 尾班船","['{ 03:00 }', '07:10', '#🞁09:15', '^#{ 00:30}', '']","['07:50']"
        """.trimIndent()

        val entries = HkkfSyncFetcher.parseTimetableCsv(csv, fallbackRouteId = "3", fallbackDirection = "outbound", syncStartAt = 999L)
        val monSat = entries.filter { it.scheduleType == "MON_SAT" }
        assertEquals(4, monSat.size)
        assertEquals("03:00", monSat[0].startTime)
        assertEquals("{}", monSat[0].remarksTc?.take(2))
        assertEquals("07:10", monSat[1].startTime)
        assertNull(monSat[1].remarksTc)
        assertEquals("09:15", monSat[2].startTime)
        assertTrue(monSat[2].remarksTc!!.contains("續往喜靈洲"))
        assertTrue(monSat[2].remarksTc!!.contains("少量貨物"))
        assertEquals("00:30", monSat[3].startTime)
        assertTrue(monSat[3].remarksEn!!.contains("Last Sailing"))
        assertTrue(monSat[3].remarksEn!!.contains("Onward to HLC"))

        val sunPh = entries.filter { it.scheduleType == "SUN_PH" }
        assertEquals(1, sunPh.size)
        assertEquals("07:50", sunPh[0].startTime)
        assertEquals(true, sunPh[0].isPublicHoliday)
    }

    @Test
    fun `parseFareTableCsv handles single-column tickets, NA dashes, and free fares`() {
        val csv = """
            type/票種,Monday to Saturday/星期一至星期六,Sunday and Public Holidays/星期日及公眾假期
            month_ticket/月票,893
            student_month_ticket/學生月票,--
            adult/成人,30.9,43.5
            child under 3 (accompanied by adult)/3歲以下小童(須有成人陪同),Free 免費,Free 免費
        """.trimIndent()

        val fares = HkkfSyncFetcher.parseFareTableCsv(csv, routeId = "1", syncStartAt = 500L)
        assertEquals(5, fares.size)

        val monthly = fares.first { it.passengerType == "monthly_ticket" }
        assertEquals("ALL", monthly.dayCategory)
        assertEquals(893.0, monthly.fareHkd, 0.001)

        assertTrue(fares.none { it.passengerType == "student_monthly_ticket" })

        val adultMonSat = fares.first { it.passengerType == "adult" && it.dayCategory == "MON_SAT" }
        val adultSun = fares.first { it.passengerType == "adult" && it.dayCategory == "SUN_PH" }
        assertEquals(30.9, adultMonSat.fareHkd, 0.001)
        assertEquals(43.5, adultSun.fareHkd, 0.001)

        val under3 = fares.first { it.passengerType == "child_under_3" && it.dayCategory == "MON_SAT" }
        assertEquals(0.0, under3.fareHkd, 0.001)
        assertTrue(under3.remarksTc!!.contains("免費"))
        assertTrue(under3.remarksEn!!.contains("Free"))
    }
}
