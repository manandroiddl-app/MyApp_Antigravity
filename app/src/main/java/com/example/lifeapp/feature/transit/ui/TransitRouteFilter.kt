package com.example.lifeapp.feature.transit.ui

import com.example.lifeapp.feature.transit.data.local.entity.TransitOperatorEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity

enum class RouteSearchMode(val label: String, val usesFloatingKeypad: Boolean) {
    WILDCARD("包含", usesFloatingKeypad = true),
    EXACT("精確", usesFloatingKeypad = true),
    FULL("全搜尋", usesFloatingKeypad = false)
}

data class RouteSearchResult(
    val filteredRoutes: List<TransitRouteEntity>,
    val digitKeys: List<Char>,
    val letterKeys: List<Char>,
    val otherKeys: List<Char>,
    val availableOperatorCodes: Set<String>
)

object TransitRouteFilter {
    private val DIGIT_ORDER = listOf('1', '2', '3', '4', '5', '6', '7', '8', '9', '0')

    fun filter(
        allRoutes: List<TransitRouteEntity>,
        operatorsByCode: Map<String, TransitOperatorEntity>,
        selectedOperatorCodes: Set<String>,
        rawQuery: String,
        mode: RouteSearchMode
    ): RouteSearchResult {
        val trimmed = rawQuery.trim()
        val queryUpper = trimmed.uppercase()
        val needleLower = trimmed.lowercase()

        val queryMatchedForOperators = if (trimmed.isEmpty()) {
            allRoutes
        } else {
            when (mode) {
                RouteSearchMode.WILDCARD ->
                    allRoutes.filter { it.searchKey.contains(queryUpper) }
                RouteSearchMode.EXACT ->
                    allRoutes.filter { it.searchKey.startsWith(queryUpper) }
                RouteSearchMode.FULL ->
                    allRoutes.filter { route ->
                        matchesFullSearch(route, operatorsByCode, needleLower)
                    }
            }
        }
        val availableOperatorCodes = queryMatchedForOperators.mapTo(mutableSetOf()) { it.operatorCode }

        val scopedRoutes = if (selectedOperatorCodes.isEmpty()) {
            allRoutes
        } else {
            allRoutes.filter { it.operatorCode in selectedOperatorCodes }
        }

        val filtered = if (trimmed.isEmpty()) {
            scopedRoutes
        } else {
            when (mode) {
                RouteSearchMode.WILDCARD ->
                    scopedRoutes.filter { it.searchKey.contains(queryUpper) }
                RouteSearchMode.EXACT ->
                    scopedRoutes.filter { it.searchKey == queryUpper }
                RouteSearchMode.FULL ->
                    scopedRoutes.filter { route ->
                        matchesFullSearch(route, operatorsByCode, needleLower)
                    }
            }
        }

        if (!mode.usesFloatingKeypad) {
            return RouteSearchResult(
                filteredRoutes = filtered,
                digitKeys = emptyList(),
                letterKeys = emptyList(),
                otherKeys = emptyList(),
                availableOperatorCodes = availableOperatorCodes
            )
        }

        val availableChars = computeAvailableNextChars(scopedRoutes, queryUpper, mode)
        return RouteSearchResult(
            filteredRoutes = filtered,
            digitKeys = DIGIT_ORDER.filter { it in availableChars },
            letterKeys = availableChars.filter { it in 'A'..'Z' }.sorted(),
            otherKeys = availableChars.filter { !it.isDigit() && it !in 'A'..'Z' }.sorted(),
            availableOperatorCodes = availableOperatorCodes
        )
    }

    private fun matchesFullSearch(
        route: TransitRouteEntity,
        operatorsByCode: Map<String, TransitOperatorEntity>,
        needleLower: String
    ): Boolean {
        val opName = TransitUiStyle.resolveOperatorDisplayName(
            operatorCode = route.operatorCode,
            dbNameTc = operatorsByCode[route.operatorCode]?.nameTc
        )
        val displayLabel = TransitUiStyle.resolveRouteDisplayLabel(route, opName)
        return route.routeNo.contains(needleLower, ignoreCase = true) ||
            route.searchKey.contains(needleLower, ignoreCase = true) ||
            displayLabel.contains(needleLower, ignoreCase = true) ||
            route.origTc.contains(needleLower, ignoreCase = true) ||
            route.origEn.contains(needleLower, ignoreCase = true) ||
            route.destTc.contains(needleLower, ignoreCase = true) ||
            route.destEn.contains(needleLower, ignoreCase = true) ||
            route.descTc?.contains(needleLower, ignoreCase = true) == true ||
            route.descEn?.contains(needleLower, ignoreCase = true) == true
    }

    private fun computeAvailableNextChars(
        scopedRoutes: List<TransitRouteEntity>,
        queryUpper: String,
        mode: RouteSearchMode
    ): Set<Char> {
        val result = mutableSetOf<Char>()
        if (queryUpper.isEmpty()) {
            for (route in scopedRoutes) {
                val key = route.searchKey
                if (mode == RouteSearchMode.WILDCARD) {
                    for (ch in key) result.add(ch)
                } else if (key.isNotEmpty()) {
                    result.add(key[0])
                }
            }
            return result
        }

        for (route in scopedRoutes) {
            val key = route.searchKey
            if (mode == RouteSearchMode.WILDCARD) {
                var fromIndex = key.indexOf(queryUpper, startIndex = 0)
                while (fromIndex >= 0) {
                    val nextIdx = fromIndex + queryUpper.length
                    if (nextIdx < key.length) {
                        result.add(key[nextIdx])
                    }
                    fromIndex = key.indexOf(queryUpper, startIndex = fromIndex + 1)
                }
            } else {
                if (key.startsWith(queryUpper) && key.length > queryUpper.length) {
                    result.add(key[queryUpper.length])
                }
            }
        }
        return result
    }
}
