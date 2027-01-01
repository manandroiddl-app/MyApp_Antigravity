package com.example.lifeapp.feature.transit.data.remote.hkkf

import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName

data class HkkfEnvelopeDto<T>(
    @SerializedName("type") val type: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("generated_timestamp") val generatedTimestamp: String? = null,
    @SerializedName("data") val data: T? = null
)

data class HkkfRouteDto(
    @SerializedName("route_id") val routeId: JsonElement? = null,
    @SerializedName("route_name_en") val routeNameEn: String? = null,
    @SerializedName("route_name_tc") val routeNameTc: String? = null,
    @SerializedName("origin_en") val originEn: String? = null,
    @SerializedName("origin_tc") val originTc: String? = null,
    @SerializedName("destination_en") val destinationEn: String? = null,
    @SerializedName("destination_tc") val destinationTc: String? = null
)

data class HkkfPierDto(
    @SerializedName("pier_id") val pierId: JsonElement? = null,
    @SerializedName("name_tc") val nameTc: String? = null,
    @SerializedName("name_en") val nameEn: String? = null,
    @SerializedName("lat") val lat: JsonElement? = null,
    @SerializedName("long") val lng: JsonElement? = null
)
