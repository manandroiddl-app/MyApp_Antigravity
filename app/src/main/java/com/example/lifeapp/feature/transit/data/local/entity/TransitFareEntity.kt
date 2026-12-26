package com.example.lifeapp.feature.transit.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "transit_fare",
    primaryKeys = [
        "operator_code",
        "route_no",
        "bound",
        "service_type",
        "passenger_type",
        "ferry_type",
        "day_category"
    ],
    indices = [
        Index(value = ["synced_at"], name = "idx_transit_fare_synced_at")
    ]
)
data class TransitFareEntity(
    @ColumnInfo(name = "operator_code") val operatorCode: String,
    @ColumnInfo(name = "route_no") val routeNo: String,
    @ColumnInfo(name = "bound") val bound: String,
    @ColumnInfo(name = "service_type") val serviceType: String,
    @ColumnInfo(name = "passenger_type") val passengerType: String,
    @ColumnInfo(name = "ferry_type") val ferryType: String,
    @ColumnInfo(name = "day_category") val dayCategory: String,
    @ColumnInfo(name = "fare_hkd") val fareHkd: Double,
    @ColumnInfo(name = "remarks_tc") val remarksTc: String? = null,
    @ColumnInfo(name = "remarks_en") val remarksEn: String? = null,
    @ColumnInfo(name = "synced_at") val syncedAt: Long = 0L
)
