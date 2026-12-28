package com.example.lifeapp.feature.transit.data.sync

import com.example.lifeapp.feature.transit.data.local.entity.TransitOperatorEntity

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

data class OperatorSyncResult(
    val operatorCode: String,
    val succeeded: Boolean,
    val summary: String,
    val errorMessage: String? = null
)

data class TransitSyncUiState(
    val isSyncing: Boolean = false,
    val progressLabel: String? = null,
    val lastSuccessAt: Long? = null,
    val completionMessage: String? = null
)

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
