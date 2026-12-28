package com.example.lifeapp.feature.transit.data.remote.kmb

import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header

/**
 * KMB / LWB open-data catalog endpoints (`https://data.etabus.gov.hk/`).
 * Daily upstream update: 05:00 HKT.
 */
interface KmbApiService {

    @GET("v1/transport/kmb/route/")
    suspend fun getRoutes(
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<KmbRouteListResponse>

    @GET("v1/transport/kmb/stop")
    suspend fun getStops(
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<KmbStopListResponse>

    @GET("v1/transport/kmb/route-stop")
    suspend fun getRouteStops(
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<KmbRouteStopListResponse>
}
