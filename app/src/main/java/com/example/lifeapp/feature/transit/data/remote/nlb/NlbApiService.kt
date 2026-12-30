package com.example.lifeapp.feature.transit.data.remote.nlb

import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Query

/**
 * New Lantao Bus (NLB) v2.0 open-data catalog endpoints (`https://rt.data.gov.hk/v2/transport/nlb/`).
 * Verified against `BusServiceOpenAPIDocumentation2.0.pdf` (Last Update: 2022-07-05).
 */
interface NlbApiService {

    @GET("route.php")
    suspend fun getRoutes(
        @Query("action") action: String = "list",
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<NlbRouteListResponse>

    @GET("stop.php")
    suspend fun getStopsForRoute(
        @Query("action") action: String = "list",
        @Query("routeId") routeId: String
    ): Response<NlbStopListResponse>
}
