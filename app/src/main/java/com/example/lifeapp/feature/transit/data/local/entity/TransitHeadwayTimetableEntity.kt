package com.example.lifeapp.feature.transit.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "transit_headway_timetable",
    primaryKeys = ["operator_code", "route_no", "bound", "service_type", "schedule_type", "entry_seq"],
    indices = [
        Index(value = ["synced_at"], name = "idx_transit_headway_timetable_synced_at")
    ]
)
data class TransitHeadwayTimetableEntity(
    @ColumnInfo(name = "operator_code") val operatorCode: String,
    @ColumnInfo(name = "route_no") val routeNo: String,
    @ColumnInfo(name = "bound") val bound: String,
    @ColumnInfo(name = "service_type") val serviceType: String,
    @ColumnInfo(name = "schedule_type") val scheduleType: String,
    @ColumnInfo(name = "entry_seq") val entrySeq: Int,
    @ColumnInfo(name = "weekday_mask") val weekdayMask: Int? = null,
    @ColumnInfo(name = "is_public_holiday") val isPublicHoliday: Boolean? = null,
    @ColumnInfo(name = "start_time") val startTime: String,
    @ColumnInfo(name = "end_time") val endTime: String? = null,
    @ColumnInfo(name = "freq_min") val freqMin: Int? = null,
    @ColumnInfo(name = "freq_max") val freqMax: Int? = null,
    @ColumnInfo(name = "remarks_tc") val remarksTc: String? = null,
    @ColumnInfo(name = "remarks_en") val remarksEn: String? = null,
    @ColumnInfo(name = "synced_at") val syncedAt: Long = 0L
)
