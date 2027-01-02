package com.example.lifeapp.feature.transit.ui

import com.example.lifeapp.feature.transit.data.local.entity.TransitOperatorEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitRouteFilterTest {

    private val operators = listOf(
        TransitOperatorEntity("KMB", "BUS", "九巴 / 龍運", "KMB / LWB", sortOrder = 1),
        TransitOperatorEntity("CTB", "BUS", "城巴", "Citybus", sortOrder = 2),
        TransitOperatorEntity("GMB", "MINIBUS", "專線小巴", "GMB", sortOrder = 4),
        TransitOperatorEntity("MTR", "RAIL", "港鐵", "MTR", sortOrder = 6),
        TransitOperatorEntity("HKKF", "FERRY", "港九小輪", "HKKF", sortOrder = 8),
        TransitOperatorEntity("SUNFERRY", "FERRY", "新渡輪", "Sun Ferry", sortOrder = 9)
    ).associateBy { it.operatorCode }

    private fun route(
        operatorCode: String,
        routeNo: String,
        origTc: String = "起點",
        origEn: String = "Origin",
        destTc: String = "終點",
        destEn: String = "Destination",
        descTc: String? = null,
        descEn: String? = null,
        region: String? = null,
        bound: String = "O",
        serviceType: String = "1"
    ) = TransitRouteEntity(
        operatorCode = operatorCode,
        routeNo = routeNo,
        bound = bound,
        serviceType = serviceType,
        mode = "BUS",
        region = region,
        origTc = origTc,
        origEn = origEn,
        destTc = destTc,
        destEn = destEn,
        descTc = descTc,
        descEn = descEn,
        searchKey = routeNo.trim().uppercase(),
        sortKey = routeNo.trim().uppercase()
    )

    private val sampleRoutes = listOf(
        route("KMB", "9", origTc = "彩福", destTc = "尖沙咀東"),
        route("KMB", "96", origTc = "康盛花園", destTc = "大埔工業邨"),
        route("KMB", "96R", origTc = "鑽石山站", destTc = "黃石碼頭"),
        route("KMB", "296A", origTc = "尚德", destTc = "牛頭角站"),
        route("KMB", "919", origTc = "火炭", destTc = "馬鞍山"),
        route("CTB", "10", origTc = "堅尼地城", destTc = "北角碼頭"),
        route("GMB", "69", origTc = "數碼港", origEn = "Cyberport", destTc = "鰂魚涌", destEn = "Quarry Bay", region = "HKI"),
        route("MTR", "EAL", origTc = "金鐘", origEn = "Admiralty", destTc = "落馬洲", destEn = "Lok Ma Chau", descTc = "東鐵綫 (落馬洲支綫)", descEn = "East Rail Line (Lok Ma Chau Branch)", serviceType = "LMC"),
        route("HKKF", "1", origTc = "中環", origEn = "Central", destTc = "南丫島(榕樹灣)", destEn = "Yung Shue Wan", descTc = "中環 - 榕樹灣"),
        route("SUNFERRY", "CECC", origTc = "中環", origEn = "Central", destTc = "長洲", destEn = "Cheung Chau", descTc = "中環 - 長洲")
    )

    @Test
    fun wildcard_emptyQuery_returnsAllRoutesAndOrderedDigitsAndLetters() {
        val result = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "",
            mode = RouteSearchMode.WILDCARD
        )

        assertEquals(sampleRoutes.size, result.filteredRoutes.size)
        assertEquals(listOf('1', '2', '6', '9', '0'), result.digitKeys)
        assertEquals(listOf('A', 'C', 'E', 'L', 'R'), result.letterKeys)
        assertTrue(result.otherKeys.isEmpty())
    }

    @Test
    fun wildcard_progressiveInput_updatesRoutesAndExcludesDeadEndNextChars() {
        val after9 = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "9",
            mode = RouteSearchMode.WILDCARD
        )
        assertEquals(listOf("9", "96", "96R", "296A", "919", "69"), after9.filteredRoutes.map { it.routeNo })
        // After '9', only '1' (from 919) and '6' (from 96/96R/296A) follow — no dead-end '9'.
        assertEquals(listOf('1', '6'), after9.digitKeys)
        assertTrue(after9.letterKeys.isEmpty())

        val after96 = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "96",
            mode = RouteSearchMode.WILDCARD
        )
        assertEquals(listOf("96", "96R", "296A"), after96.filteredRoutes.map { it.routeNo })
        assertTrue(after96.digitKeys.isEmpty())
        assertEquals(listOf('A', 'R'), after96.letterKeys)
    }

    @Test
    fun exact_emptyQuery_showsAllRoutes_andUsesPrefixKeypad() {
        val emptyResult = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "",
            mode = RouteSearchMode.EXACT
        )
        assertEquals(sampleRoutes.size, emptyResult.filteredRoutes.size)
        // First characters only: 1, 2, 6, 9 and C, E
        assertEquals(listOf('1', '2', '6', '9'), emptyResult.digitKeys)
        assertEquals(listOf('C', 'E'), emptyResult.letterKeys)

        val only9 = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "9",
            mode = RouteSearchMode.EXACT
        )
        assertEquals(listOf("9"), only9.filteredRoutes.map { it.routeNo })
        // Prefix-based keypad still offers 1 and 6 so 919, 96, 96R remain reachable.
        assertEquals(listOf('1', '6'), only9.digitKeys)

        val only96 = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "96",
            mode = RouteSearchMode.EXACT
        )
        assertEquals(listOf("96"), only96.filteredRoutes.map { it.routeNo })
        assertEquals(listOf('R'), only96.letterKeys)
    }

    @Test
    fun exact_canReachMultiCharRouteWhenShorterExactRouteDoesNotExist() {
        val routes = listOf(route("KMB", "96"), route("KMB", "968"))
        val after9 = TransitRouteFilter.filter(
            allRoutes = routes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "9",
            mode = RouteSearchMode.EXACT
        )
        assertTrue(after9.filteredRoutes.isEmpty())
        assertEquals(listOf('6'), after9.digitKeys)
    }

    @Test
    fun fullSearch_matchesLabelsAndBilingualFields_andHidesKeypad() {
        val byMtrLabel = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "東鐵綫",
            mode = RouteSearchMode.FULL
        )
        assertEquals(listOf("EAL"), byMtrLabel.filteredRoutes.map { it.routeNo })
        assertTrue(byMtrLabel.digitKeys.isEmpty())
        assertTrue(byMtrLabel.letterKeys.isEmpty())

        val byFerryOp = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "港九小輪",
            mode = RouteSearchMode.FULL
        )
        assertEquals(listOf("HKKF"), byFerryOp.filteredRoutes.map { it.operatorCode })

        val bySunFerryOp = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "新渡輪",
            mode = RouteSearchMode.FULL
        )
        assertEquals(listOf("SUNFERRY"), bySunFerryOp.filteredRoutes.map { it.operatorCode })

        val byEnglishDest = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "quarry bay",
            mode = RouteSearchMode.FULL
        )
        assertEquals(listOf("69"), byEnglishDest.filteredRoutes.map { it.routeNo })

        val byEnglishDesc = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "lok ma chau branch",
            mode = RouteSearchMode.FULL
        )
        assertEquals(listOf("EAL"), byEnglishDesc.filteredRoutes.map { it.routeNo })
    }

    @Test
    fun operatorFilter_scopesRoutesAndKeypadCharacters() {
        val result = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = setOf("CTB"),
            rawQuery = "",
            mode = RouteSearchMode.WILDCARD
        )
        assertEquals(listOf("10"), result.filteredRoutes.map { it.routeNo })
        assertEquals(listOf('1', '0'), result.digitKeys)
        assertTrue(result.letterKeys.isEmpty())
    }

    @Test
    fun wildcard_availableOperators_filtersToMatchingRoutesOnly() {
        val result = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "9",
            mode = RouteSearchMode.WILDCARD
        )
        assertEquals(setOf("KMB", "GMB"), result.availableOperatorCodes)

        val after96 = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "96",
            mode = RouteSearchMode.WILDCARD
        )
        assertEquals(setOf("KMB"), after96.availableOperatorCodes)
    }

    @Test
    fun exact_availableOperators_usesPrefixMatchingAlignedWithKeypad() {
        val routes = listOf(
            route("KMB", "96"),
            route("KMB", "968"),
            route("CTB", "196"),
            route("GMB", "91")
        )
        val after9 = TransitRouteFilter.filter(
            allRoutes = routes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "9",
            mode = RouteSearchMode.EXACT
        )
        // Exact match has no routes for "9", yet prefix-matching keeps KMB and GMB available (and excludes CTB "196").
        assertTrue(after9.filteredRoutes.isEmpty())
        assertEquals(setOf("KMB", "GMB"), after9.availableOperatorCodes)
    }

    @Test
    fun fullSearch_availableOperators_filtersToMatchingRoutesOnly() {
        val byCentral = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "中環",
            mode = RouteSearchMode.FULL
        )
        assertEquals(setOf("HKKF", "SUNFERRY"), byCentral.availableOperatorCodes)

        val byCyberport = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = emptySet(),
            rawQuery = "cyberport",
            mode = RouteSearchMode.FULL
        )
        assertEquals(setOf("GMB"), byCyberport.availableOperatorCodes)
    }

    @Test
    fun multiSelectOperator_filtersRoutesAndKeypad_whileKeepingAllMatchingOperatorsAvailable() {
        val result = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = setOf("CTB", "GMB"),
            rawQuery = "",
            mode = RouteSearchMode.WILDCARD
        )
        assertEquals(listOf("10", "69"), result.filteredRoutes.map { it.routeNo })
        assertEquals(listOf('1', '6', '9', '0'), result.digitKeys)
        assertTrue(result.letterKeys.isEmpty())
        assertEquals(setOf("KMB", "CTB", "GMB", "MTR", "HKKF", "SUNFERRY"), result.availableOperatorCodes)

        val withQuery = TransitRouteFilter.filter(
            allRoutes = sampleRoutes,
            operatorsByCode = operators,
            selectedOperatorCodes = setOf("CTB", "GMB"),
            rawQuery = "9",
            mode = RouteSearchMode.WILDCARD
        )
        // Routes are scoped to CTB + GMB -> only GMB 69 matches "9".
        assertEquals(listOf("69"), withQuery.filteredRoutes.map { it.routeNo })
        // availableOperatorCodes still reflects ALL operators matching "9" (KMB + GMB) so KMB can be added.
        assertEquals(setOf("KMB", "GMB"), withQuery.availableOperatorCodes)
    }

    @Test
    fun displayLabels_andGmbRegionLabels_matchSpec() {
        val mtrRoute = sampleRoutes.first { it.operatorCode == "MTR" }
        val hkkfRoute = sampleRoutes.first { it.operatorCode == "HKKF" }
        val sunFerryRoute = sampleRoutes.first { it.operatorCode == "SUNFERRY" }
        val kmbRoute = sampleRoutes.first { it.operatorCode == "KMB" && it.routeNo == "96R" }

        assertEquals("東鐵綫", TransitUiStyle.resolveRouteDisplayLabel(mtrRoute, "港鐵"))
        assertEquals("港九小輪", TransitUiStyle.resolveRouteDisplayLabel(hkkfRoute, "港九小輪"))
        assertEquals("新渡輪", TransitUiStyle.resolveRouteDisplayLabel(sunFerryRoute, "新渡輪"))
        assertEquals("96R", TransitUiStyle.resolveRouteDisplayLabel(kmbRoute, "九巴 / 龍運"))

        assertEquals("港島", TransitUiStyle.regionLabel("HKI"))
        assertEquals("九龍", TransitUiStyle.regionLabel("KLN"))
        assertEquals("新界", TransitUiStyle.regionLabel("NT"))
        assertNull(TransitUiStyle.regionLabel(null))
    }
}
