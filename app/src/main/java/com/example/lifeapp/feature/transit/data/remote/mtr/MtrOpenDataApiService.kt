package com.example.lifeapp.feature.transit.data.remote.mtr

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers

/**
 * MTR Corporation open-data CSV endpoints (`https://opendata.mtr.com.hk/`).
 * Shared by MTR Bus (`MTRB`), MTR Heavy Rail (`MTR`), and Light Rail (`LRT`).
 *
 * Overrides the default `Accept: application/json` header added by `@Named("transitSync")`.
 */
interface MtrOpenDataApiService {

    @Headers("Accept: text/csv, text/plain, */*")
    @GET("data/mtr_bus_routes.csv")
    suspend fun getMtrBusRoutes(
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<ResponseBody>

    @Headers("Accept: text/csv, text/plain, */*")
    @GET("data/mtr_bus_stops.csv")
    suspend fun getMtrBusStops(
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<ResponseBody>

    @Headers("Accept: text/csv, text/plain, */*")
    @GET("data/mtr_lines_and_stations.csv")
    suspend fun getMtrLinesAndStations(
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<ResponseBody>

    @Headers("Accept: text/csv, text/plain, */*")
    @GET("data/light_rail_routes_and_stops.csv")
    suspend fun getLightRailRoutesAndStops(
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<ResponseBody>
}
