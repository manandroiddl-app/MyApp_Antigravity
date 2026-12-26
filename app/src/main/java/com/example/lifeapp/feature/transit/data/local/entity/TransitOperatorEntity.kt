package com.example.lifeapp.feature.transit.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

@Entity(
    tableName = "transit_operator",
    primaryKeys = ["operator_code"]
)
data class TransitOperatorEntity(
    @ColumnInfo(name = "operator_code") val operatorCode: String,
    @ColumnInfo(name = "mode") val mode: String,
    @ColumnInfo(name = "name_tc") val nameTc: String,
    @ColumnInfo(name = "name_en") val nameEn: String,
    @ColumnInfo(name = "website_url") val websiteUrl: String? = null,
    @ColumnInfo(name = "sort_order") val sortOrder: Int = 0,
    @ColumnInfo(name = "enabled") val enabled: Boolean = true,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0L
)
