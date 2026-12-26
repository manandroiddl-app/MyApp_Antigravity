package com.example.lifeapp.feature.transit.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "transit_stop",
    primaryKeys = ["operator_code", "stop_id"],
    indices = [
        Index(value = ["operator_code", "stop_code"], name = "idx_transit_stop_operator_stop_code"),
        Index(value = ["name_tc"], name = "idx_transit_stop_name_tc"),
        Index(value = ["name_en"], name = "idx_transit_stop_name_en"),
        Index(value = ["lat", "lng"], name = "idx_transit_stop_lat_lng")
    ]
)
data class TransitStopEntity(
    @ColumnInfo(name = "operator_code") val operatorCode: String,
    @ColumnInfo(name = "stop_id") val stopId: String,
    @ColumnInfo(name = "stop_code") val stopCode: String? = null,
    @ColumnInfo(name = "mode") val mode: String,
    @ColumnInfo(name = "name_tc") val nameTc: String,
    @ColumnInfo(name = "name_en") val nameEn: String,
    @ColumnInfo(name = "location_tc") val locationTc: String? = null,
    @ColumnInfo(name = "location_en") val locationEn: String? = null,
    @ColumnInfo(name = "lat") val lat: Double? = null,
    @ColumnInfo(name = "lng") val lng: Double? = null,
    @ColumnInfo(name = "enabled") val enabled: Boolean = true,
    @ColumnInfo(name = "remarks_tc") val remarksTc: String? = null,
    @ColumnInfo(name = "remarks_en") val remarksEn: String? = null,
    @ColumnInfo(name = "source_timestamp") val sourceTimestamp: String? = null,
    @ColumnInfo(name = "synced_at") val syncedAt: Long = 0L
)
