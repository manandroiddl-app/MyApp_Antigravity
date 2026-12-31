package com.example.lifeapp.feature.transit.data.remote.gmb

import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path

/**
 * Green Minibus (GMB) open-data catalog endpoints (`https://data.etagmb.gov.hk/`).
 * Verified against `GMB_ETA_API_Specification.pdf` v1.1 (November 2021).
 */
interface GmbApiService {

    @GET("route")
    suspend fun getAllRoutes(
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<GmbRouteListAllResponse>

    @GET("route/{region}/{route_code}")
    suspend fun getRouteDetail(
        @Path("region") region: String,
        @Path("route_code") routeCode: String
    ): Response<GmbRouteDetailResponse>

    @GET("route-stop/{route_id}/{route_seq}")
    suspend fun getRouteStops(
        @Path("route_id") routeId: String,
        @Path("route_seq") routeSeq: Int
    ): Response<GmbRouteStopResponse>

    @GET("stop/{stop_id}")
    suspend fun getStop(
        @Path("stop_id") stopId: String
    ): Response<GmbStopResponse>

    @GET("last-update/route")
    suspend fun getLastUpdateRoutes(): Response<GmbLastUpdateRouteResponse>

    @GET("last-update/stop")
    suspend fun getLastUpdateStops(): Response<GmbLastUpdateStopResponse>

    @GET("last-update/route-stop")
    suspend fun getLastUpdateRouteStops(): Response<GmbLastUpdateRouteStopResponse>
}
