package com.example.lifeapp.feature.transit.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

@Entity(
    tableName = "transit_sync_state",
    primaryKeys = ["operator_code", "dataset"]
)
data class TransitSyncStateEntity(
    @ColumnInfo(name = "operator_code") val operatorCode: String,
    @ColumnInfo(name = "dataset") val dataset: String,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "last_success_at") val lastSuccessAt: Long? = null,
    @ColumnInfo(name = "last_attempt_at") val lastAttemptAt: Long? = null,
    @ColumnInfo(name = "remote_timestamp") val remoteTimestamp: String? = null,
    @ColumnInfo(name = "etag") val etag: String? = null,
    @ColumnInfo(name = "row_count") val rowCount: Int = 0,
    @ColumnInfo(name = "last_error") val lastError: String? = null
)
