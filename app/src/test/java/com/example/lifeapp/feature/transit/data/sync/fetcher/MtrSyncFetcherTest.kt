package com.example.lifeapp.feature.transit.data.sync.fetcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MtrSyncFetcherTest {

    @Test
    fun `parseCsv skips blank rows splits branches and supplements missing RAC`() {
        val csv = "\uFEFF" + """
            "Line Code","Direction","Station Code","Station ID","Chinese Name","English Name","Sequence"
            "EAL","DT","LOW","76","羅湖","Lo Wu",1.00
            "EAL","DT","UNI","71","大學","University",2.00
            "EAL","DT","FOT","69","火炭","Fo Tan",3.00
            "EAL","DT","SHT","68","沙田","Sha Tin",4.00
            "EAL","UT","SHT","68","沙田","Sha Tin",1.00
            "EAL","UT","FOT","69","火炭","Fo Tan",2.00
            "EAL","UT","UNI","71","大學","University",3.00
            "EAL","UT","LOW","76","羅湖","Lo Wu",4.00
            "EAL","LMC-DT","LMC","78","落馬洲","Lok Ma Chau",1.00
            "EAL","LMC-DT","SHT","68","沙田","Sha Tin",2.00
            "TKL","TKS-DT","LHP","57","康城","LOHAS Park",1.00
            "TKL","TKS-DT","TKO","50","將軍澳","Tseung Kwan O",2.00
            "TKL","TKS-DT","TIK","49","調景嶺","Tiu Keng Leng",3.00
            ,,,,,,
            ,,,,,,
        """.trimIndent()

        val parsed = MtrSyncFetcher.parseCsv(
            rawCsv = csv,
            syncStartAt = 1000L,
            sourceTimestamp = "Mon, 01 Dec 2026 00:00:00 GMT"
        )

        // Routes: EAL MAIN (DT, UT) + EAL LMC (DT) + EAL RAC (DT, UT) + TKL TKS (DT) = 6
        assertEquals(6, parsed.routes.size)

        val ealMainDt = parsed.routes.first { it.routeNo == "EAL" && it.serviceType == "MAIN" && it.bound == "DT" }
        assertEquals("MTR", ealMainDt.operatorCode)
        assertEquals("RAIL", ealMainDt.mode)
        assertEquals("DOWN", ealMainDt.apiBound)
        assertEquals("EAL", ealMainDt.apiRouteId)
        assertEquals("羅湖", ealMainDt.origTc)
        assertEquals("沙田", ealMainDt.destTc)
        assertEquals("Lo Wu", ealMainDt.origEn)
        assertEquals("Sha Tin", ealMainDt.destEn)
        assertFalse(ealMainDt.isSpecial)
        assertEquals("EAL", ealMainDt.searchKey)
        assertEquals("EAL", ealMainDt.sortKey)
        assertEquals("Mon, 01 Dec 2026 00:00:00 GMT", ealMainDt.sourceTimestamp)

        val ealLmcDt = parsed.routes.first { it.routeNo == "EAL" && it.serviceType == "LMC" && it.bound == "DT" }
        assertEquals("落馬洲", ealLmcDt.origTc)
        assertEquals("東鐵綫 (落馬洲支綫)", ealLmcDt.descTc)
        assertFalse(ealLmcDt.isSpecial)

        val tklTksDt = parsed.routes.first { it.routeNo == "TKL" && it.serviceType == "TKS" && it.bound == "DT" }
        assertEquals("康城", tklTksDt.origTc)
        assertEquals("調景嶺", tklTksDt.destTc)
        assertEquals("將軍澳綫 (康城支綫)", tklTksDt.descTc)

        // Supplemented RAC stop and EAL RAC branches
        val racStop = parsed.stops.first { it.stopCode == "RAC" }
        assertEquals("70", racStop.stopId)
        assertEquals("馬場", racStop.nameTc)
        assertEquals("Racecourse", racStop.nameEn)
        assertNull(racStop.lat)
        assertNull(racStop.lng)
        assertTrue(racStop.enabled)

        val ealRacUt = parsed.routes.first { it.routeNo == "EAL" && it.serviceType == "RAC" && it.bound == "UT" }
        assertEquals("UP", ealRacUt.apiBound)
        assertTrue(ealRacUt.isSpecial)
        assertEquals("東鐵綫 (經馬場)", ealRacUt.descTc)

        val ealRacDtStops = parsed.routeStops
            .filter { it.routeNo == "EAL" && it.serviceType == "RAC" && it.bound == "DT" }
            .sortedBy { it.seq }
        assertEquals(listOf("76", "71", "70", "68"), ealRacDtStops.map { it.stopId })
        assertEquals(listOf(1, 2, 3, 4), ealRacDtStops.map { it.seq })
    }

    @Test
    fun `parseCsv does not duplicate RAC when already present in CSV`() {
        val csv = """
            "Line Code","Direction","Station Code","Station ID","Chinese Name","English Name","Sequence"
            "EAL","DT","UNI","71","大學","University",1.00
            "EAL","DT","RAC","70","馬場","Racecourse",2.00
            "EAL","DT","SHT","68","沙田","Sha Tin",3.00
        """.trimIndent()

        val parsed = MtrSyncFetcher.parseCsv(csv, syncStartAt = 2000L)

        assertEquals(1, parsed.routes.size)
        assertEquals(1, parsed.stops.count { it.stopCode == "RAC" })
        assertEquals(0, parsed.routes.count { it.serviceType == "RAC" })
        assertEquals(3, parsed.routeStops.size)
    }

    @Test
    fun `parseCsv preserves shared station codes with distinct line station ids`() {
        val csv = """
            "Line Code","Direction","Station Code","Station ID","Chinese Name","English Name","Sequence"
            "AEL","DT","KOW","45","九龍","Kowloon",1.00
            "AEL","DT","HOK","44","香港","Hong Kong",2.00
            "TCL","DT","KOW","40","九龍","Kowloon",1.00
            "TCL","DT","HOK","39","香港","Hong Kong",2.00
        """.trimIndent()

        val parsed = MtrSyncFetcher.parseCsv(csv, syncStartAt = 3000L)

        val hokStops = parsed.stops.filter { it.stopCode == "HOK" }
        assertEquals(setOf("44", "39"), hokStops.map { it.stopId }.toSet())
        val kowStops = parsed.stops.filter { it.stopCode == "KOW" }
        assertEquals(setOf("45", "40"), kowStops.map { it.stopId }.toSet())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `parseCsv rejects missing headers`() {
        MtrSyncFetcher.parseCsv("WRONG,HEADER\n1,2", syncStartAt = 1000L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `parseCsv rejects empty data rows`() {
        val headerOnly = "\"Line Code\",\"Direction\",\"Station Code\",\"Station ID\",\"Chinese Name\",\"English Name\",\"Sequence\""
        MtrSyncFetcher.parseCsv(headerOnly, syncStartAt = 1000L)
    }
}
