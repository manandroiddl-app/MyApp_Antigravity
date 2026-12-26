package com.example.lifeapp.feature.transit.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "transit_route_stop",
    primaryKeys = ["operator_code", "route_no", "bound", "service_type", "seq"],
    indices = [
        Index(value = ["operator_code", "stop_id"], name = "idx_transit_route_stop_operator_stop"),
        Index(value = ["synced_at"], name = "idx_transit_route_stop_synced_at")
    ]
)
data class TransitRouteStopEntity(
    @ColumnInfo(name = "operator_code") val operatorCode: String,
    @ColumnInfo(name = "route_no") val routeNo: String,
    @ColumnInfo(name = "bound") val bound: String,
    @ColumnInfo(name = "service_type") val serviceType: String,
    @ColumnInfo(name = "seq") val seq: Int,
    @ColumnInfo(name = "stop_id") val stopId: String,
    @ColumnInfo(name = "stop_name_override_tc") val stopNameOverrideTc: String? = null,
    @ColumnInfo(name = "stop_name_override_en") val stopNameOverrideEn: String? = null,
    @ColumnInfo(name = "fare_weekday") val fareWeekday: Double? = null,
    @ColumnInfo(name = "fare_holiday") val fareHoliday: Double? = null,
    @ColumnInfo(name = "observe_only") val observeOnly: Boolean = false,
    @ColumnInfo(name = "source_timestamp") val sourceTimestamp: String? = null,
    @ColumnInfo(name = "synced_at") val syncedAt: Long = 0L
)
