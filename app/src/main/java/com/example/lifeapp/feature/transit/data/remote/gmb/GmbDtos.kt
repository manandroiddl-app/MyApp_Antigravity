package com.example.lifeapp.feature.transit.data.remote.gmb

import com.example.lifeapp.feature.transit.data.local.entity.TransitHeadwayTimetableEntity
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

data class GmbRouteListAllResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: GmbRouteListAllData? = null
)

data class GmbRouteListAllData(
    @SerializedName("routes") val routes: Map<String, List<String>>? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
)

data class GmbRouteDetailResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: List<GmbRouteVariantDto>? = null
)

/**
 * A single route variant returned by `GET /route/{region}/{route_code}`.
 * Note spec quirk: `region` and `route_code` may be omitted on 2nd+ variants —
 * always pass the request parameters as fallbacks.
 */
data class GmbRouteVariantDto(
    @SerializedName("region") val region: String? = null,
    @SerializedName("route_code") val routeCode: String? = null,
    @SerializedName("route_id") val routeId: JsonElement? = null,
    @SerializedName("description_tc") val descriptionTc: String? = null,
    @SerializedName("description_en") val descriptionEn: String? = null,
    @SerializedName("directions") val directions: List<GmbDirectionDto>? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
) {
    /**
     * Expands this variant into directional [TransitRouteEntity] and [TransitHeadwayTimetableEntity] rows.
     */
    fun toEntities(
        fallbackRegion: String,
        fallbackRouteCode: String,
        syncStartAt: Long
    ): Pair<List<TransitRouteEntity>, List<TransitHeadwayTimetableEntity>> {
        val resolvedRouteId = routeId.asIdStringOrNullLenient() ?: return emptyList<TransitRouteEntity>() to emptyList()
        val resolvedRegion = (region.trimmedOrNull() ?: fallbackRegion.trimmedOrNull())?.uppercase()
        val resolvedRouteCode = routeCode.trimmedOrNull() ?: fallbackRouteCode.trimmedOrNull()
            ?: return emptyList<TransitRouteEntity>() to emptyList()

        val descTc = descriptionTc.trimmedOrNull()
        val descEn = descriptionEn.trimmedOrNull()
        val isNormal = (descTc == null && descEn == null) ||
            descTc == "正常班次" ||
            descEn.equals("Normal Schedule", ignoreCase = true)
        val isSpecial = !isNormal

        val routes = mutableListOf<TransitRouteEntity>()
        val headways = mutableListOf<TransitHeadwayTimetableEntity>()

        directions.orEmpty().forEach { direction ->
            val routeSeq = direction.routeSeq.asIntOrNullLenient() ?: return@forEach
            val bound = routeSeq.toString()
            val origTc = direction.origTc.trimmedOrEmpty()
            val origEn = direction.origEn.trimmedOrEmpty()
            val destTc = direction.destTc.trimmedOrEmpty()
            val destEn = direction.destEn.trimmedOrEmpty()
            val remarksTc = direction.remarksTc.trimmedOrNull()
            val remarksEn = direction.remarksEn.trimmedOrNull()

            val isCircular = destTc.contains("循環") ||
                destEn.contains("circular", ignoreCase = true) ||
                descTc?.contains("循環") == true ||
                descEn?.contains("circular", ignoreCase = true) == true

            val upperRoute = resolvedRouteCode.uppercase()
            val isOvernight = remarksTc?.contains("通宵") == true ||
                descTc?.contains("通宵") == true ||
                remarksEn?.contains("overnight", ignoreCase = true) == true ||
                descEn?.contains("overnight", ignoreCase = true) == true ||
                (upperRoute.startsWith("N") && upperRoute.length >= 2 && upperRoute[1].isDigit())

            routes += TransitRouteEntity(
                operatorCode = "GMB",
                routeNo = resolvedRouteCode,
                bound = bound,
                serviceType = resolvedRouteId,
                mode = "MINIBUS",
                region = resolvedRegion,
                apiRouteId = resolvedRouteId,
                apiBound = bound,
                lineRef = null,
                origTc = origTc,
                origEn = origEn,
                destTc = destTc,
                destEn = destEn,
                descTc = descTc,
                descEn = descEn,
                remarksTc = remarksTc,
                remarksEn = remarksEn,
                isCircular = isCircular,
                isOvernight = isOvernight,
                isSpecial = isSpecial,
                searchKey = TransitKeyUtils.buildSearchKey(resolvedRouteCode),
                sortKey = TransitKeyUtils.buildSortKey(resolvedRouteCode),
                sourceTimestamp = direction.dataTimestamp.trimmedOrNull() ?: dataTimestamp.trimmedOrNull(),
                syncedAt = syncStartAt
            )

            direction.headways.orEmpty().forEachIndexed { index, headway ->
                headway.toEntity(
                    routeNo = resolvedRouteCode,
                    bound = bound,
                    routeId = resolvedRouteId,
                    fallbackSeq = index + 1,
                    syncStartAt = syncStartAt
                )?.let { headways += it }
            }
        }

        return routes to headways
    }
}

data class GmbDirectionDto(
    @SerializedName("route_seq") val routeSeq: JsonElement? = null,
    @SerializedName("orig_tc") val origTc: String? = null,
    @SerializedName("orig_en") val origEn: String? = null,
    @SerializedName("dest_tc") val destTc: String? = null,
    @SerializedName("dest_en") val destEn: String? = null,
    @SerializedName("remarks_tc") val remarksTc: String? = null,
    @SerializedName("remarks_en") val remarksEn: String? = null,
    @SerializedName("headways") val headways: List<GmbHeadwayDto>? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
)

data class GmbHeadwayDto(
    @SerializedName("weekdays") val weekdays: List<Boolean>? = null,
    @SerializedName("public_holiday") val publicHoliday: Boolean? = null,
    @SerializedName("headway_seq") val headwaySeq: JsonElement? = null,
    @SerializedName("start_time") val startTime: String? = null,
    @SerializedName("end_time") val endTime: String? = null,
    @SerializedName("frequency") val frequency: JsonElement? = null,
    @SerializedName("frequency_upper") val frequencyUpper: JsonElement? = null
) {
    fun toEntity(
        routeNo: String,
        bound: String,
        routeId: String,
        fallbackSeq: Int,
        syncStartAt: Long
    ): TransitHeadwayTimetableEntity? {
        val resolvedStartTime = startTime.trimmedOrNull() ?: return null
        val seq = headwaySeq.asIntOrNullLenient() ?: fallbackSeq
        return TransitHeadwayTimetableEntity(
            operatorCode = "GMB",
            routeNo = routeNo,
            bound = bound,
            serviceType = routeId,
            scheduleType = SCHEDULE_TYPE_HEADWAY,
            entrySeq = seq,
            weekdayMask = computeWeekdayMask(weekdays),
            isPublicHoliday = publicHoliday,
            startTime = resolvedStartTime,
            endTime = endTime.trimmedOrNull(),
            freqMin = frequency.asIntOrNullLenient(),
            freqMax = frequencyUpper.asIntOrNullLenient(),
            remarksTc = null,
            remarksEn = null,
            syncedAt = syncStartAt
        )
    }

    companion object {
        const val SCHEDULE_TYPE_HEADWAY = "HEADWAY"

        /**
         * Packs GMB's 7-element `weekdays` array (Monday = index 0 .. Sunday = index 6)
         * into a 7-bit mask (Mon = bit 0 .. Sun = bit 6).
         */
        fun computeWeekdayMask(weekdays: List<Boolean>?): Int? {
            if (weekdays.isNullOrEmpty()) return null
            var mask = 0
            for (i in 0 until minOf(weekdays.size, 7)) {
                if (weekdays[i]) {
                    mask = mask or (1 shl i)
                }
            }
            return mask
        }
    }
}

data class GmbRouteStopResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: GmbRouteStopData? = null
)

data class GmbRouteStopData(
    @SerializedName("route_stops") val routeStops: List<GmbRouteStopItemDto>? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
)

data class GmbRouteStopItemDto(
    @SerializedName("stop_seq") val stopSeq: JsonElement? = null,
    @SerializedName("stop_id") val stopId: JsonElement? = null,
    @SerializedName("name_tc") val nameTc: String? = null,
    @SerializedName("name_en") val nameEn: String? = null
) {
    fun toEntity(
        routeNo: String,
        routeSeq: Int,
        routeId: String,
        dataTimestamp: String?,
        fallbackSeq: Int,
        syncStartAt: Long
    ): TransitRouteStopEntity? {
        val resolvedStopId = stopId.asIdStringOrNullLenient() ?: return null
        val resolvedSeq = stopSeq.asIntOrNullLenient() ?: fallbackSeq
        return TransitRouteStopEntity(
            operatorCode = "GMB",
            routeNo = routeNo,
            bound = routeSeq.toString(),
            serviceType = routeId,
            seq = resolvedSeq,
            stopId = resolvedStopId,
            stopNameOverrideTc = nameTc.trimmedOrNull(),
            stopNameOverrideEn = nameEn.trimmedOrNull(),
            fareWeekday = null,
            fareHoliday = null,
            observeOnly = false,
            sourceTimestamp = dataTimestamp.trimmedOrNull(),
            syncedAt = syncStartAt
        )
    }
}

data class GmbStopResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: GmbStopDataDto? = null
)

data class GmbStopDataDto(
    @SerializedName("coordinates") val coordinates: GmbStopCoordinatesDto? = null,
    @SerializedName("enabled") val enabled: Boolean? = null,
    @SerializedName("remarks_tc") val remarksTc: String? = null,
    @SerializedName("remarks_en") val remarksEn: String? = null,
    @SerializedName("data_timestamp") val dataTimestamp: String? = null
) {
    fun toEntity(
        stopId: String,
        fallbackNameTc: String?,
        fallbackNameEn: String?,
        syncStartAt: Long
    ): TransitStopEntity? {
        val resolvedStopId = stopId.trimmedOrNull() ?: return null
        val wgs84 = coordinates?.wgs84
        return TransitStopEntity(
            operatorCode = "GMB",
            stopId = resolvedStopId,
            stopCode = null,
            mode = "MINIBUS",
            nameTc = fallbackNameTc.trimmedOrEmpty(),
            nameEn = fallbackNameEn.trimmedOrEmpty(),
            locationTc = null,
            locationEn = null,
            lat = wgs84?.latitude.asDoubleOrNullLenient(),
            lng = wgs84?.longitude.asDoubleOrNullLenient(),
            enabled = enabled ?: true,
            remarksTc = remarksTc.trimmedOrNull(),
            remarksEn = remarksEn.trimmedOrNull(),
            sourceTimestamp = dataTimestamp.trimmedOrNull(),
            syncedAt = syncStartAt
        )
    }
}

data class GmbStopCoordinatesDto(
    @SerializedName("wgs84") val wgs84: GmbLatLngDto? = null
)

data class GmbLatLngDto(
    @SerializedName("latitude") val latitude: JsonElement? = null,
    @SerializedName("longitude") val longitude: JsonElement? = null
)

data class GmbLastUpdateRouteResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: GmbLastUpdateRouteData? = null
)

data class GmbLastUpdateRouteData(
    @SerializedName("data_timestamp") val dataTimestamp: List<GmbRouteLastUpdateItem>? = null
)

data class GmbRouteLastUpdateItem(
    @SerializedName("route_id") val routeId: JsonElement? = null,
    @SerializedName("route_seq") val routeSeq: JsonElement? = null,
    @SerializedName("last_update_date") val lastUpdateDate: String? = null
)

data class GmbLastUpdateRouteStopResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: GmbLastUpdateRouteData? = null
)

data class GmbLastUpdateStopResponse(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: GmbLastUpdateStopData? = null
)

data class GmbLastUpdateStopData(
    @SerializedName("data_timestamp") val dataTimestamp: List<GmbStopLastUpdateItem>? = null
)

data class GmbStopLastUpdateItem(
    @SerializedName("stop_id") val stopId: JsonElement? = null,
    @SerializedName("last_update_date") val lastUpdateDate: String? = null
)
