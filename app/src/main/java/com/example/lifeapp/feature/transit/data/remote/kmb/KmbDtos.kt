package com.example.lifeapp.feature.transit.data.remote.kmb

import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitStopEntity
import com.example.lifeapp.feature.transit.data.sync.util.TransitKeyUtils
import com.example.lifeapp.feature.transit.data.sync.util.asDoubleOrNullLenient
import com.example.lifeapp.feature.transit.data.sync.util.asIntOrNullLenient
import com.example.lifeapp.feature.transit.data.sync.util.trimmedOrEmpty
import com.example.lifeapp.feature.transit.data.sync.util.trimmedOrNull
import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName

data class KmbRouteListResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: List<KmbRouteDto>? = null
)

data class KmbRouteDto(
    @SerializedName("co") val co: String? = null,
    @SerializedName("route") val route: String? = null,
    @SerializedName("bound") val bound: String? = null,
    @SerializedName("service_type") val serviceType: String? = null,
    @SerializedName("orig_en") val origEn: String? = null,
    @SerializedName("orig_tc") val origTc: String? = null,
    @SerializedName("dest_en") val destEn: String? = null,
    @SerializedName("dest_tc") val destTc: String? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
) {
    fun toEntity(syncStartAt: Long): TransitRouteEntity? {
        val routeNo = route.trimmedOrNull() ?: return null
        val boundCode = bound.trimmedOrNull() ?: return null
        val serviceTypeCode = serviceType.trimmedOrNull() ?: return null
        val apiBound = when (boundCode.uppercase()) {
            "O" -> "outbound"
            "I" -> "inbound"
            else -> null
        }
        val upperRoute = routeNo.uppercase()
        val isOvernight = upperRoute.startsWith("N") && upperRoute.length >= 2 &&
            (upperRoute[1].isDigit() || upperRoute[1] == 'A')

        return TransitRouteEntity(
            operatorCode = "KMB",
            routeNo = routeNo,
            bound = boundCode.uppercase(),
            serviceType = serviceTypeCode,
            mode = "BUS",
            region = null,
            apiRouteId = routeNo,
            apiBound = apiBound,
            lineRef = null,
            origTc = origTc.trimmedOrEmpty(),
            origEn = origEn.trimmedOrEmpty(),
            destTc = destTc.trimmedOrEmpty(),
            destEn = destEn.trimmedOrEmpty(),
            descTc = null,
            descEn = null,
            remarksTc = null,
            remarksEn = null,
            isCircular = false,
            isOvernight = isOvernight,
            isSpecial = false,
            searchKey = TransitKeyUtils.buildSearchKey(routeNo),
            sortKey = TransitKeyUtils.buildSortKey(routeNo),
            sourceTimestamp = dataTimestamp.trimmedOrNull(),
            syncedAt = syncStartAt
        )
    }
}

data class KmbStopListResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: List<KmbStopDto>? = null
)

data class KmbStopDto(
    @SerializedName("stop") val stop: String? = null,
    @SerializedName("name_tc") val nameTc: String? = null,
    @SerializedName("name_en") val nameEn: String? = null,
    @SerializedName("lat") val lat: JsonElement? = null,
    @SerializedName("long") val lng: JsonElement? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
) {
    fun toEntity(syncStartAt: Long): TransitStopEntity? {
        val stopId = stop.trimmedOrNull() ?: return null
        return TransitStopEntity(
            operatorCode = "KMB",
            stopId = stopId,
            stopCode = null,
            mode = "BUS",
            nameTc = nameTc.trimmedOrEmpty(),
            nameEn = nameEn.trimmedOrEmpty(),
            locationTc = null,
            locationEn = null,
            lat = lat.asDoubleOrNullLenient(),
            lng = lng.asDoubleOrNullLenient(),
            enabled = true,
            remarksTc = null,
            remarksEn = null,
            sourceTimestamp = dataTimestamp.trimmedOrNull(),
            syncedAt = syncStartAt
        )
    }
}

data class KmbRouteStopListResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: List<KmbRouteStopDto>? = null
)

data class KmbRouteStopDto(
    @SerializedName("co") val co: String? = null,
    @SerializedName("route") val route: String? = null,
    @SerializedName("bound") val bound: String? = null,
    @SerializedName("service_type") val serviceType: String? = null,
    @SerializedName("seq") val seq: JsonElement? = null,
    @SerializedName("stop") val stop: String? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
) {
    fun toEntity(syncStartAt: Long): TransitRouteStopEntity? {
        val routeNo = route.trimmedOrNull() ?: return null
        val boundCode = bound.trimmedOrNull() ?: return null
        val serviceTypeCode = serviceType.trimmedOrNull() ?: return null
        val seqNo = seq.asIntOrNullLenient() ?: return null
        val stopId = stop.trimmedOrNull() ?: return null

        return TransitRouteStopEntity(
            operatorCode = "KMB",
            routeNo = routeNo,
            bound = boundCode.uppercase(),
            serviceType = serviceTypeCode,
            seq = seqNo,
            stopId = stopId,
            stopNameOverrideTc = null,
            stopNameOverrideEn = null,
            fareWeekday = null,
            fareHoliday = null,
            observeOnly = false,
            sourceTimestamp = dataTimestamp.trimmedOrNull(),
            syncedAt = syncStartAt
        )
    }
}
