package com.example.lifeapp.feature.transit.data.remote.ctb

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

data class CtbCompanyResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: CtbCompanyDto? = null
)

data class CtbCompanyDto(
    @SerializedName("co") val co: String? = null,
    @SerializedName("name_tc") val nameTc: String? = null,
    @SerializedName("name_en") val nameEn: String? = null,
    @SerializedName("url") val url: String? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
)

data class CtbRouteListResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: List<CtbRouteDto>? = null
)

data class CtbRouteDto(
    @SerializedName("co") val co: String? = null,
    @SerializedName("route") val route: String? = null,
    @SerializedName("orig_tc") val origTc: String? = null,
    @SerializedName("orig_en") val origEn: String? = null,
    @SerializedName("dest_tc") val destTc: String? = null,
    @SerializedName("dest_en") val destEn: String? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
) {
    /**
     * Converts a route master entry into a directional [TransitRouteEntity].
     * For inbound (`"I"`), origin and destination are swapped because CTB's `/route/CTB`
     * endpoint only returns one record per route number (outbound order).
     */
    fun toEntity(bound: String, syncStartAt: Long): TransitRouteEntity? {
        val routeNo = route.trimmedOrNull() ?: return null
        val normalizedBound = bound.trim().uppercase()
        val apiBound = when (normalizedBound) {
            "O" -> "outbound"
            "I" -> "inbound"
            else -> return null
        }

        val isInbound = normalizedBound == "I"
        val resolvedOrigTc = if (isInbound) destTc.trimmedOrEmpty() else origTc.trimmedOrEmpty()
        val resolvedOrigEn = if (isInbound) destEn.trimmedOrEmpty() else origEn.trimmedOrEmpty()
        val resolvedDestTc = if (isInbound) origTc.trimmedOrEmpty() else destTc.trimmedOrEmpty()
        val resolvedDestEn = if (isInbound) origEn.trimmedOrEmpty() else destEn.trimmedOrEmpty()

        val upperRoute = routeNo.uppercase()
        val isOvernight = upperRoute.startsWith("N") && upperRoute.length >= 2 &&
            (upperRoute[1].isDigit() || upperRoute[1] == 'A')

        return TransitRouteEntity(
            operatorCode = "CTB",
            routeNo = routeNo,
            bound = normalizedBound,
            serviceType = "1",
            mode = "BUS",
            region = null,
            apiRouteId = routeNo,
            apiBound = apiBound,
            lineRef = null,
            origTc = resolvedOrigTc,
            origEn = resolvedOrigEn,
            destTc = resolvedDestTc,
            destEn = resolvedDestEn,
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

data class CtbRouteStopListResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: List<CtbRouteStopDto>? = null
)

data class CtbRouteStopDto(
    @SerializedName("co") val co: String? = null,
    @SerializedName("route") val route: String? = null,
    @SerializedName("dir") val dir: String? = null,
    @SerializedName("seq") val seq: JsonElement? = null,
    @SerializedName("stop") val stop: String? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
) {
    fun toEntity(fallbackRouteNo: String, fallbackBound: String, syncStartAt: Long): TransitRouteStopEntity? {
        val routeNo = route.trimmedOrNull() ?: fallbackRouteNo.trimmedOrNull() ?: return null
        val boundCode = dir.trimmedOrNull()?.uppercase() ?: fallbackBound.trim().uppercase()
        val seqNo = seq.asIntOrNullLenient() ?: return null
        val stopId = stop.trimmedOrNull() ?: return null

        return TransitRouteStopEntity(
            operatorCode = "CTB",
            routeNo = routeNo,
            bound = boundCode,
            serviceType = "1",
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

data class CtbStopResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: CtbStopDto? = null
)

data class CtbStopDto(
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
            operatorCode = "CTB",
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
