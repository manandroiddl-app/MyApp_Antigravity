package com.example.lifeapp.feature.transit.data.sync.util

/**
 * Normalizes route numbers for prefix search and natural sort order.
 * Examples:
 * - "2"   -> "0002"
 * - "10"  -> "0010"
 * - "74B" -> "0074B"
 * - "K66" -> "K0066"
 * - "EAL" -> "EAL"
 */
object TransitKeyUtils {

    private val ROUTE_NO_PARTS_REGEX = Regex("^([A-Za-z]*)(\\d+)(.*)$")

    fun buildSearchKey(routeNo: String): String {
        return routeNo.trim().uppercase()
    }

    fun buildSortKey(routeNo: String): String {
        val normalized = buildSearchKey(routeNo)
        val match = ROUTE_NO_PARTS_REGEX.matchEntire(normalized) ?: return normalized
        val prefix = match.groupValues[1]
        val number = match.groupValues[2].padStart(4, '0')
        val suffix = match.groupValues[3]
        return "$prefix$number$suffix"
    }
}
