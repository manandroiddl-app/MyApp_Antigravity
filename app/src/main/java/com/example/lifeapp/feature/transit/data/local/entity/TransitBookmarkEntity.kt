package com.example.lifeapp.feature.transit.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "transit_bookmark",
    indices = [
        Index(
            value = ["operator_code", "route_no", "bound", "service_type", "stop_id", "seq"],
            unique = true,
            name = "idx_transit_bookmark_unique_target"
        ),
        Index(
            value = ["sort_order", "created_at"],
            name = "idx_transit_bookmark_order"
        )
    ]
)
data class TransitBookmarkEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "bookmark_id") val bookmarkId: Long = 0L,
    @ColumnInfo(name = "bookmark_type") val bookmarkType: String,
    @ColumnInfo(name = "operator_code") val operatorCode: String,
    @ColumnInfo(name = "route_no") val routeNo: String,
    @ColumnInfo(name = "bound") val bound: String,
    @ColumnInfo(name = "service_type") val serviceType: String,
    @ColumnInfo(name = "stop_id") val stopId: String = "",
    @ColumnInfo(name = "seq") val seq: Int = 0,
    @ColumnInfo(name = "custom_label") val customLabel: String? = null,
    @ColumnInfo(name = "snapshot_dest_tc") val snapshotDestTc: String? = null,
    @ColumnInfo(name = "snapshot_stop_name_tc") val snapshotStopNameTc: String? = null,
    @ColumnInfo(name = "sort_order") val sortOrder: Int = 0,
    @ColumnInfo(name = "created_at") val createdAt: Long = 0L
)
