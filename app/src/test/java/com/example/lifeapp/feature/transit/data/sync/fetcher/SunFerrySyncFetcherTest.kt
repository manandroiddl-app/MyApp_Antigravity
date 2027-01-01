package com.example.lifeapp.feature.transit.data.sync.fetcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SunFerrySyncFetcherTest {

    @Test
    fun `seeded catalog has separate CE5 and CE6 piers and 16 directional routes`() {
        val piers = SunFerrySyncFetcher.seedPiers(syncStartAt = 100L)
        assertEquals(9, piers.size)
        assertTrue(piers.any { it.stopId == "CE5" && it.nameEn == "Central Pier 5" })
        assertTrue(piers.any { it.stopId == "CE6" && it.nameEn == "Central Pier 6" })

        val routes = SunFerrySyncFetcher.seedRoutes(syncStartAt = 100L)
        assertEquals(16, routes.size)
        val cecc = routes.first { it.routeNo == "CECC" }
        assertEquals("CECC", cecc.serviceType)
        assertEquals("O", cecc.bound)
        assertEquals("Central Pier 5", cecc.origEn)

        val cemw = routes.first { it.routeNo == "CEMW" }
        assertEquals("Central Pier 6", cemw.origEn)

        val routeStops = SunFerrySyncFetcher.seedRouteStops(syncStartAt = 100L)
        assertEquals(32, routeStops.size)
        assertEquals("CE5", routeStops.first { it.routeNo == "CECC" && it.seq == 1 }.stopId)
        assertEquals("CE6", routeStops.first { it.routeNo == "CEMW" && it.seq == 1 }.stopId)
    }

    @Test
    fun `normalizeTimeTo24h handles 12am, 00am, and mixed 24h pm quirks`() {
        assertEquals("00:30", SunFerrySyncFetcher.normalizeTimeTo24h("12:30 a.m."))
        assertEquals("00:30", SunFerrySyncFetcher.normalizeTimeTo24h("00:30 a.m."))
        assertEquals("06:10", SunFerrySyncFetcher.normalizeTimeTo24h("6:10 a.m."))
        assertEquals("12:00", SunFerrySyncFetcher.normalizeTimeTo24h("12:00 p.m."))
        assertEquals("13:30", SunFerrySyncFetcher.normalizeTimeTo24h("1:30 p.m."))
        assertEquals("22:00", SunFerrySyncFetcher.normalizeTimeTo24h("22:00 p.m."))
        assertEquals("23:30", SunFerrySyncFetcher.normalizeTimeTo24h("23:30 p.m."))
    }

    @Test
    fun `parseTimetableCsv maps _cht codes and handles Chi Ma Wan character variant`() {
        val ccCsv = """
            方向,服務日子,服務時段,備註
            中環 至 長洲,星期一至六 (公眾假期除外),6:10 a.m.,1
            中環 至 長洲,星期一至五 (公眾假期除外),1:00 p.m.,2
        """.trimIndent()

        val ccEntries = SunFerrySyncFetcher.parseTimetableCsv(ccCsv, SunFerrySyncFetcher.SLUG_CENTRAL_CHEUNGCHAU, 200L)
        assertEquals(2, ccEntries.size)
        assertEquals("CECC", ccEntries[0].routeNo)
        assertEquals("MON_SAT", ccEntries[0].scheduleType)
        assertEquals("06:10", ccEntries[0].startTime)
        assertEquals("普通渡輪及可載貨", ccEntries[0].remarksTc)
        assertEquals("Ordinary ferry service and freight service is allowed", ccEntries[0].remarksEn)
        assertEquals("MON_FRI", ccEntries[1].scheduleType)
        assertEquals("13:00", ccEntries[1].startTime)

        val iiCsv = """
            方向,服務日子,服務時段,備註
            長洲 至 芝蔴灣,每天,6:35 a.m.,2
        """.trimIndent()
        val iiEntries = SunFerrySyncFetcher.parseTimetableCsv(iiCsv, SunFerrySyncFetcher.SLUG_INTERISLANDS, 200L)
        assertEquals(1, iiEntries.size)
        assertEquals("IICHCCMW", iiEntries[0].routeNo)
        assertEquals("DAILY", iiEntries[0].scheduleType)
        assertEquals("終點站為梅窩", iiEntries[0].remarksTc)
        assertEquals("Service terminated at Mui Wo", iiEntries[0].remarksEn)
    }

    @Test
    fun `parseFareTableCsv supports standard, inner-harbour free fare, and inter-islands layouts`() {
        val ccFare = """
            乘客,服務日子,服務性質,收費(港幣),備註
            單程 - 成人,星期一至六 (公眾假期除外),普通船 - 普通客位,16.7,
            單程 - 成人,星期一至六 (公眾假期除外),普通船 - 豪華客位,26.1,
            單程 - 成人,星期日及公眾假期,高速船,47.6,
            假日來回票 - 成人,星期日及公眾假期,高速船,64.4,1
        """.trimIndent()
        val ccEntries = SunFerrySyncFetcher.parseFareTableCsv(ccFare, SunFerrySyncFetcher.SLUG_CENTRAL_CHEUNGCHAU, 300L)
        assertEquals(4, ccEntries.size)
        assertEquals("ORDINARY_DELUXE", ccEntries[1].ferryType)
        assertEquals("FAST", ccEntries[2].ferryType)
        assertTrue(ccEntries[3].remarksEn!!.contains("first trip must start from Cheung Chau"))

        val npFare = """
            乘客,服務日子,收費,備註
            單程 - 3歲以下小童 (由成人陪同),每天,免費,1
            月票,每天,400.0,2
        """.trimIndent()
        val npEntries = SunFerrySyncFetcher.parseFareTableCsv(npFare, SunFerrySyncFetcher.SLUG_NORTHPOINT_HUNGHOM, 300L)
        assertEquals(2, npEntries.size)
        assertEquals("NPHH", npEntries[0].routeNo)
        assertEquals(0.0, npEntries[0].fareHkd, 0.001)
        assertTrue(npEntries[0].remarksEn!!.contains("95 cm"))
        assertEquals("monthly_ticket", npEntries[1].passengerType)
        assertEquals(400.0, npEntries[1].fareHkd, 0.001)

        val iiFare = """
            航線,乘客,收費(港幣),備註
            坪洲—芝蔴灣,單程 - 成人,16.3,
            梅窩—長洲,單程 - 成人,16.3,
        """.trimIndent()
        val iiEntries = SunFerrySyncFetcher.parseFareTableCsv(iiFare, SunFerrySyncFetcher.SLUG_INTERISLANDS, 300L)
        assertEquals(2, iiEntries.size)
        assertEquals("IIPECCMW", iiEntries[0].routeNo)
        assertEquals("IIMUWCHC", iiEntries[1].routeNo)
        assertTrue(iiEntries[0].remarksEn!!.contains("Peng Chau - Chi Ma Wan"))
    }
}
