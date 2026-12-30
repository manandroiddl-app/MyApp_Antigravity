package com.example.lifeapp.feature.transit.data.remote.nlb

import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitStopEntity
import com.example.lifeapp.feature.transit.data.sync.util.TransitKeyUtils
import com.example.lifeapp.feature.transit.data.sync.util.asDoubleOrNullLenient
import com.example.lifeapp.feature.transit.data.sync.util.asIdStringOrNullLenient
import com.example.lifeapp.feature.transit.data.sync.util.asIntOrNullLenient
import com.example.lifeapp.feature.transit.data.sync.util.trimmedOrEmpty
import com.example.lifeapp.feature.transit.data.sync.util.trimmedOrNull
import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName

data class NlbRouteListResponse(
    @SerializedName("routes") val routes: List<NlbRouteDto>? = null
)

data class NlbRouteDto(
    @SerializedName("routeId") val routeId: JsonElement? = null,
    @SerializedName("routeNo") val routeNo: String? = null,
    @SerializedName("routeName_c") val routeNameTc: String? = null,
    @SerializedName("routeName_e") val routeNameEn: String? = null,
    @SerializedName("overnightRoute") val overnightRoute: JsonElement? = null,
    @SerializedName("specialRoute") val specialRoute: JsonElement? = null
) {
    /**
     * Converts an NLB route entry into a [TransitRouteEntity].
     * Each direction/variant has its own unique `routeId`, stored in both `service_type`
     * (4-column PK discriminator) and `api_route_id`.
     */
    fun toEntity(syncStartAt: Long): TransitRouteEntity? {
        val resolvedRouteId = routeId.asIdStringOrNullLenient() ?: return null
        val resolvedRouteNo = routeNo.trimmedOrNull() ?: return null

        val fullNameTc = routeNameTc.trimmedOrEmpty()
        val fullNameEn = routeNameEn.trimmedOrEmpty()
        val (origTc, destTc) = splitRouteEndpoints(fullNameTc)
        val (origEn, destEn) = splitRouteEndpoints(fullNameEn)

        return TransitRouteEntity(
            operatorCode = "NLB",
            routeNo = resolvedRouteNo,
            bound = NLB_BOUND,
            serviceType = resolvedRouteId,
            mode = "BUS",
            region = null,
            apiRouteId = resolvedRouteId,
            apiBound = null,
            lineRef = null,
            origTc = origTc,
            origEn = origEn,
            destTc = destTc,
            destEn = destEn,
            descTc = fullNameTc.ifBlank { null },
            descEn = fullNameEn.ifBlank { null },
            remarksTc = null,
            remarksEn = null,
            isCircular = false,
            isOvernight = overnightRoute.asIntOrNullLenient() == 1,
            isSpecial = specialRoute.asIntOrNullLenient() == 1,
            searchKey = TransitKeyUtils.buildSearchKey(resolvedRouteNo),
            sortKey = TransitKeyUtils.buildSortKey(resolvedRouteNo),
            sourceTimestamp = null,
            syncedAt = syncStartAt
        )
    }

    companion object {
        const val NLB_BOUND = "O"

        internal fun splitRouteEndpoints(routeName: String): Pair<String, String> {
            val trimmed = routeName.trim()
            if (trimmed.isEmpty()) return "" to ""
            val separatorIndex = trimmed.indexOf('>').takeIf { it >= 0 }
                ?: trimmed.indexOf('＞').takeIf { it >= 0 }
                ?: return trimmed to trimmed
            val orig = trimmed.substring(0, separatorIndex).trim()
            val dest = trimmed.substring(separatorIndex + 1).trim()
            return orig to dest.ifEmpty { orig }
        }
    }
}

data class NlbStopListResponse(
    @SerializedName("stops") val stops: List<NlbStopDto>? = null
)

data class NlbStopDto(
    @SerializedName("stopId") val stopId: JsonElement? = null,
    @SerializedName("stopName_c") val stopNameTc: String? = null,
    @SerializedName("stopName_e") val stopNameEn: String? = null,
    @SerializedName("stopLocation_c") val stopLocationTc: String? = null,
    @SerializedName("stopLocation_e") val stopLocationEn: String? = null,
    @SerializedName("latitude") val latitude: JsonElement? = null,
    @SerializedName("longitude") val longitude: JsonElement? = null,
    @SerializedName("fare") val fare: JsonElement? = null,
    @SerializedName("fareHoliday") val fareHoliday: JsonElement? = null,
    @SerializedName("someDepartureObserveOnly") val someDepartureObserveOnly: JsonElement? = null
) {
    fun toStopEntity(syncStartAt: Long): TransitStopEntity? {
        val resolvedStopId = stopId.asIdStringOrNullLenient() ?: return null
        return TransitStopEntity(
            operatorCode = "NLB",
            stopId = resolvedStopId,
            stopCode = null,
            mode = "BUS",
            nameTc = stopNameTc.trimmedOrEmpty(),
            nameEn = stopNameEn.trimmedOrEmpty(),
            locationTc = stopLocationTc.trimmedOrNull(),
            locationEn = stopLocationEn.trimmedOrNull(),
            lat = latitude.asDoubleOrNullLenient(),
            lng = longitude.asDoubleOrNullLenient(),
            enabled = true,
            remarksTc = null,
            remarksEn = null,
            sourceTimestamp = null,
            syncedAt = syncStartAt
        )
    }

    fun toRouteStopEntity(
        routeNo: String,
        routeId: String,
        seq: Int,
        syncStartAt: Long
    ): TransitRouteStopEntity? {
        val resolvedStopId = stopId.asIdStringOrNullLenient() ?: return null
        return TransitRouteStopEntity(
            operatorCode = "NLB",
            routeNo = routeNo,
            bound = NlbRouteDto.NLB_BOUND,
            serviceType = routeId,
            seq = seq,
            stopId = resolvedStopId,
            stopNameOverrideTc = null,
            stopNameOverrideEn = null,
            fareWeekday = fare.asDoubleOrNullLenient(),
            fareHoliday = fareHoliday.asDoubleOrNullLenient(),
            observeOnly = someDepartureObserveOnly.asIntOrNullLenient() == 1,
            sourceTimestamp = null,
            syncedAt = syncStartAt
        )
    }
}
