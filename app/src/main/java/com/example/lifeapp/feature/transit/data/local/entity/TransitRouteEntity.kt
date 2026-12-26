package com.example.lifeapp.feature.transit.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "transit_route",
    primaryKeys = ["operator_code", "route_no", "bound", "service_type"],
    indices = [
        Index(value = ["operator_code", "search_key"], name = "idx_transit_route_operator_search"),
        Index(value = ["mode", "sort_key"], name = "idx_transit_route_mode_sort"),
        Index(value = ["operator_code", "region", "sort_key"], name = "idx_transit_route_operator_region_sort"),
        Index(value = ["synced_at"], name = "idx_transit_route_synced_at")
    ]
)
data class TransitRouteEntity(
    @ColumnInfo(name = "operator_code") val operatorCode: String,
    @ColumnInfo(name = "route_no") val routeNo: String,
    @ColumnInfo(name = "bound") val bound: String,
    @ColumnInfo(name = "service_type") val serviceType: String,
    @ColumnInfo(name = "mode") val mode: String,
    @ColumnInfo(name = "region") val region: String? = null,
    @ColumnInfo(name = "api_route_id") val apiRouteId: String? = null,
    @ColumnInfo(name = "api_bound") val apiBound: String? = null,
    @ColumnInfo(name = "line_ref") val lineRef: String? = null,
    @ColumnInfo(name = "orig_tc") val origTc: String,
    @ColumnInfo(name = "orig_en") val origEn: String,
    @ColumnInfo(name = "dest_tc") val destTc: String,
    @ColumnInfo(name = "dest_en") val destEn: String,
    @ColumnInfo(name = "desc_tc") val descTc: String? = null,
    @ColumnInfo(name = "desc_en") val descEn: String? = null,
    @ColumnInfo(name = "remarks_tc") val remarksTc: String? = null,
    @ColumnInfo(name = "remarks_en") val remarksEn: String? = null,
    @ColumnInfo(name = "is_circular") val isCircular: Boolean = false,
    @ColumnInfo(name = "is_overnight") val isOvernight: Boolean = false,
    @ColumnInfo(name = "is_special") val isSpecial: Boolean = false,
    @ColumnInfo(name = "search_key") val searchKey: String,
    @ColumnInfo(name = "sort_key") val sortKey: String,
    @ColumnInfo(name = "source_timestamp") val sourceTimestamp: String? = null,
    @ColumnInfo(name = "synced_at") val syncedAt: Long = 0L
) {
    /** Convenience composite key for Compose LazyColumn keys (not stored in SQLite). */
    val routeKey: String
        get() = "$operatorCode|$routeNo|$bound|$serviceType"
}
