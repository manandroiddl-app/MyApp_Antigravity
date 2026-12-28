package com.example.lifeapp.feature.transit.data.remote.ctb

import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path

/**
 * Citybus (CTB) v2 open-data catalog endpoints (`https://rt.data.gov.hk/`).
 * Verified against `bus_eta_api_specifications.pdf` v2.01 (July 2023).
 * v1.0 / v1.1 were discontinued after 31 Dec 2023; all former NWFB routes are under `CTB`.
 */
interface CtbApiService {

    @GET("v2/transport/citybus/company/{company_id}")
    suspend fun getCompany(
        @Path("company_id") companyId: String = "CTB"
    ): Response<CtbCompanyResponse>

    @GET("v2/transport/citybus/route/{company_id}")
    suspend fun getRoutes(
        @Path("company_id") companyId: String = "CTB",
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<CtbRouteListResponse>

    @GET("v2/transport/citybus/route-stop/{company_id}/{route}/{direction}")
    suspend fun getRouteStops(
        @Path("company_id") companyId: String = "CTB",
        @Path("route") route: String,
        @Path("direction") direction: String
    ): Response<CtbRouteStopListResponse>

    @GET("v2/transport/citybus/stop/{stop_id}")
    suspend fun getStop(
        @Path("stop_id") stopId: String
    ): Response<CtbStopResponse>
}
