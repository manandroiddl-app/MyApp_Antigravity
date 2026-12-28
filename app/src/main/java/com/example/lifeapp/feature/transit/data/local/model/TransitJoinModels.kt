package com.example.lifeapp.feature.transit.data.local.model

import androidx.room.ColumnInfo

data class RouteStopWithDetails(
    @ColumnInfo(name = "operator_code") val operatorCode: String,
    @ColumnInfo(name = "route_no") val routeNo: String,
    @ColumnInfo(name = "bound") val bound: String,
    @ColumnInfo(name = "service_type") val serviceType: String,
    @ColumnInfo(name = "seq") val seq: Int,
    @ColumnInfo(name = "stop_id") val stopId: String,
    @ColumnInfo(name = "stop_code") val stopCode: String?,
    @ColumnInfo(name = "name_tc") val nameTc: String?,
    @ColumnInfo(name = "name_en") val nameEn: String?,
    @ColumnInfo(name = "location_tc") val locationTc: String?,
    @ColumnInfo(name = "location_en") val locationEn: String?,
    @ColumnInfo(name = "lat") val lat: Double?,
    @ColumnInfo(name = "lng") val lng: Double?,
    @ColumnInfo(name = "enabled") val enabled: Boolean?,
    @ColumnInfo(name = "fare_weekday") val fareWeekday: Double?,
    @ColumnInfo(name = "fare_holiday") val fareHoliday: Double?,
    @ColumnInfo(name = "observe_only") val observeOnly: Boolean
)

data class BookmarkWithDetails(
    @ColumnInfo(name = "bookmark_id") val bookmarkId: Long,
    @ColumnInfo(name = "bookmark_type") val bookmarkType: String,
    @ColumnInfo(name = "operator_code") val operatorCode: String,
    @ColumnInfo(name = "route_no") val routeNo: String,
    @ColumnInfo(name = "bound") val bound: String,
    @ColumnInfo(name = "service_type") val serviceType: String,
    @ColumnInfo(name = "stop_id") val stopId: String,
    @ColumnInfo(name = "seq") val seq: Int,
    @ColumnInfo(name = "custom_label") val customLabel: String?,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "mode") val mode: String?,
    @ColumnInfo(name = "api_route_id") val apiRouteId: String?,
    @ColumnInfo(name = "api_bound") val apiBound: String?,
    @ColumnInfo(name = "orig_tc") val origTc: String?,
    @ColumnInfo(name = "orig_en") val origEn: String?,
    @ColumnInfo(name = "dest_tc") val destTc: String?,
    @ColumnInfo(name = "dest_en") val destEn: String?,
    @ColumnInfo(name = "stop_code") val stopCode: String?,
    @ColumnInfo(name = "stop_name_tc") val stopNameTc: String?,
    @ColumnInfo(name = "stop_name_en") val stopNameEn: String?,
    @ColumnInfo(name = "snapshot_dest_tc") val snapshotDestTc: String?,
    @ColumnInfo(name = "snapshot_stop_name_tc") val snapshotStopNameTc: String?
)
