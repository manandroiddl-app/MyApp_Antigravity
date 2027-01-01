package com.example.lifeapp.feature.transit.data.sync

import com.example.lifeapp.feature.transit.data.local.entity.TransitOperatorEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitSyncStateEntity
import com.example.lifeapp.feature.transit.data.remote.ctb.CtbRouteDto

enum class SyncMode {
    FULL_REFRESH,
    ONGOING_SYNC
}

object TransitDatasets {
    const val ROUTES = "ROUTES"
    const val STOPS = "STOPS"
    const val ROUTE_STOPS = "ROUTE_STOPS"
    const val TIMETABLES = "TIMETABLES"
    const val FARES = "FARES"
}

object TransitSyncStatus {
    const val IDLE = "IDLE"
    const val SYNCING = "SYNCING"
    const val SUCCESS = "SUCCESS"
    const val FAILED = "FAILED"
}

/**
 * Operator-specific payload capturing only the datasets or keys that failed with a
 * retryable error in Pass 1, allowing Pass 2 to recover them sequentially without
 * re-fetching already-succeeded items.
 */
sealed interface PendingRetryPlan {
    val operatorCode: String
    val syncStartAt: Long

    data class Kmb(
        override val operatorCode: String = "KMB",
        override val syncStartAt: Long,
        val failedDatasets: Set<String>,
        val prevRoutesState: TransitSyncStateEntity?,
        val prevStopsState: TransitSyncStateEntity?,
        val prevRouteStopsState: TransitSyncStateEntity?
    ) : PendingRetryPlan

    data class Ctb(
        override val operatorCode: String = "CTB",
        override val syncStartAt: Long,
        val fullRetry: Boolean,
        val failedRouteStopKeys: Set<String> = emptySet(),
        val failedStopIds: Set<String> = emptySet(),
        val nonRetryableRouteStopErrors: Map<String, String> = emptyMap(),
        val nonRetryableStopErrors: Map<String, String> = emptyMap(),
        val masterRoutesByNo: Map<String, CtbRouteDto> = emptyMap(),
        val routesRemoteTs: String? = null,
        val routesEtag: String? = null,
        val companyUrl: String? = null,
        val prevRouteCount: Int = 0,
        val prevRouteStopCount: Int = 0,
        val prevStopCount: Int = 0,
        val prevRoutesState: TransitSyncStateEntity? = null,
        val prevStopsState: TransitSyncStateEntity? = null,
        val prevRouteStopsState: TransitSyncStateEntity? = null
    ) : PendingRetryPlan

    data class Nlb(
        override val operatorCode: String = "NLB",
        override val syncStartAt: Long,
        val fullRetry: Boolean,
        val failedRouteIds: Set<String> = emptySet(),
        val nonRetryableRouteErrors: Map<String, String> = emptyMap(),
        val routesById: Map<String, TransitRouteEntity> = emptyMap(),
        val routesEtag: String? = null,
        val prevStopCount: Int = 0,
        val prevRouteStopCount: Int = 0,
        val prevRoutesState: TransitSyncStateEntity? = null,
        val prevStopsState: TransitSyncStateEntity? = null,
        val prevRouteStopsState: TransitSyncStateEntity? = null
    ) : PendingRetryPlan

    data class Gmb(
        override val operatorCode: String = "GMB",
        override val syncStartAt: Long,
        val fullRetry: Boolean,
        val failedRouteCodes: Set<String> = emptySet(), // "region|routeCode"
        val failedRouteStopKeys: Set<String> = emptySet(), // "routeId|routeSeq"
        val failedStopIds: Set<String> = emptySet(),
        val failedStopNames: Map<String, Pair<String, String>> = emptyMap(),
        val routeNoById: Map<String, String> = emptyMap(),
        val nonRetryableRouteErrors: Map<String, String> = emptyMap(),
        val nonRetryableRouteStopErrors: Map<String, String> = emptyMap(),
        val nonRetryableStopErrors: Map<String, String> = emptyMap(),
        val routesRemoteTs: String? = null,
        val routesEtag: String? = null,
        val prevRouteCount: Int = 0,
        val prevHeadwayCount: Int = 0,
        val prevRouteStopCount: Int = 0,
        val prevStopCount: Int = 0,
        val prevRoutesState: TransitSyncStateEntity? = null,
        val prevHeadwaysState: TransitSyncStateEntity? = null,
        val prevRouteStopsState: TransitSyncStateEntity? = null,
        val prevStopsState: TransitSyncStateEntity? = null
    ) : PendingRetryPlan

    data class Mtrb(
        override val operatorCode: String = "MTRB",
        override val syncStartAt: Long,
        val failedDatasets: Set<String>,
        val prevRoutesState: TransitSyncStateEntity?,
        val prevStopsState: TransitSyncStateEntity?,
        val prevRouteStopsState: TransitSyncStateEntity?
    ) : PendingRetryPlan

    data class Mtr(
        override val operatorCode: String = "MTR",
        override val syncStartAt: Long,
        val prevRoutesState: TransitSyncStateEntity?,
        val prevStopsState: TransitSyncStateEntity?,
        val prevRouteStopsState: TransitSyncStateEntity?
    ) : PendingRetryPlan

    data class Lrt(
        override val operatorCode: String = "LRT",
        override val syncStartAt: Long,
        val prevRoutesState: TransitSyncStateEntity?,
        val prevStopsState: TransitSyncStateEntity?,
        val prevRouteStopsState: TransitSyncStateEntity?
    ) : PendingRetryPlan

    data class Hkkf(
        override val operatorCode: String = "HKKF",
        override val syncStartAt: Long,
        val fullRetry: Boolean = false,
        val routeIds: List<String> = emptyList(),
        val failedPierIds: Set<String> = emptySet(),
        val failedTimetableKeys: Set<String> = emptySet(), // "routeId|direction"
        val failedFareRouteIds: Set<String> = emptySet(),
        val nonRetryableErrors: Map<String, String> = emptyMap(),
        val prevRoutesState: TransitSyncStateEntity? = null,
        val prevStopsState: TransitSyncStateEntity? = null,
        val prevRouteStopsState: TransitSyncStateEntity? = null,
        val prevTimetablesState: TransitSyncStateEntity? = null,
        val prevFaresState: TransitSyncStateEntity? = null
    ) : PendingRetryPlan

    data class SunFerry(
        override val operatorCode: String = "SUNFERRY",
        override val syncStartAt: Long,
        val failedTimetableSlugs: Set<String> = emptySet(),
        val failedFareSlugs: Set<String> = emptySet(),
        val nonRetryableErrors: Map<String, String> = emptyMap(),
        val prevRoutesState: TransitSyncStateEntity? = null,
        val prevStopsState: TransitSyncStateEntity? = null,
        val prevRouteStopsState: TransitSyncStateEntity? = null,
        val prevTimetablesState: TransitSyncStateEntity? = null,
        val prevFaresState: TransitSyncStateEntity? = null
    ) : PendingRetryPlan
}

data class OperatorSyncResult(
    val operatorCode: String,
    val succeeded: Boolean,
    val summary: String,
    val errorMessage: String? = null,
    val retryPlan: PendingRetryPlan? = null,
    val hasRetryableFailures: Boolean = false,
    val recoveredByRetry: Boolean = false
)

enum class SyncRunOutcome {
    SUCCESS,
    PARTIAL_OR_FAILED,
    RETRYABLE_OFFLINE,
    ALREADY_RUNNING
}

data class TransitSyncUiState(
    val isSyncing: Boolean = false,
    val progressLabel: String? = null,
    val lastSuccessAt: Long? = null,
    val completionMessage: String? = null,
    val operatorStatuses: Map<String, String> = emptyMap(),
    val failedOperators: List<String> = emptyList()
)

object TransitRetryPolicy {
    val RETRYABLE_HTTP_CODES: Set<Int> = setOf(403, 429, 500, 502, 503, 504)

    fun isRetryableHttpCode(code: Int): Boolean = code in RETRYABLE_HTTP_CODES

    /**
     * Parses a short status token emitted by fetchers (e.g. "429", "404", "SocketTimeoutException", "empty").
     */
    fun isRetryableFailureToken(token: String): Boolean {
        val trimmed = token.trim()
        val numericCode = trimmed.toIntOrNull()
        if (numericCode != null) {
            return isRetryableHttpCode(numericCode)
        }
        // Non-numeric failure reasons from fetchers are IO/network exceptions or empty payloads.
        return trimmed.isNotEmpty()
    }
}

object TransitOperatorCatalog {

    fun seedOperators(
        enabledOperators: Set<String>,
        updatedAt: Long
    ): List<TransitOperatorEntity> = listOf(
        TransitOperatorEntity("KMB", "BUS", "九巴 / 龍運", "KMB / LWB", null, 1, "KMB" in enabledOperators, updatedAt),
        TransitOperatorEntity("CTB", "BUS", "城巴", "Citybus", null, 2, "CTB" in enabledOperators, updatedAt),
        TransitOperatorEntity("NLB", "BUS", "新大嶼山巴士", "NLB", null, 3, "NLB" in enabledOperators, updatedAt),
        TransitOperatorEntity("GMB", "MINIBUS", "專線小巴", "GMB", null, 4, "GMB" in enabledOperators, updatedAt),
        TransitOperatorEntity("MTRB", "BUS", "港鐵巴士", "MTR Bus", null, 5, "MTRB" in enabledOperators, updatedAt),
        TransitOperatorEntity("MTR", "RAIL", "港鐵", "MTR", null, 6, "MTR" in enabledOperators, updatedAt),
        TransitOperatorEntity("LRT", "LIGHT_RAIL", "輕鐵", "Light Rail", null, 7, "LRT" in enabledOperators, updatedAt),
        TransitOperatorEntity("HKKF", "FERRY", "港九小輪", "HKKF", null, 8, "HKKF" in enabledOperators, updatedAt),
        TransitOperatorEntity("SUNFERRY", "FERRY", "新渡輪", "Sun Ferry", null, 9, "SUNFERRY" in enabledOperators, updatedAt)
    )
}
