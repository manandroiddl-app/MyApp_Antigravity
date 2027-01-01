package com.example.lifeapp.feature.transit.data.remote.hkkf

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.Path

interface HkkfApiService {

    @GET("opendata/route")
    suspend fun getRoutes(
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<HkkfEnvelopeDto<List<HkkfRouteDto>>>

    @GET("opendata/pier/{pier_id}")
    suspend fun getPier(
        @Path("pier_id") pierId: String,
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<HkkfEnvelopeDto<HkkfPierDto>>

    @GET("opendata/time_table/{route_id}/{direction}")
    @Headers("Accept: text/csv, text/plain, */*")
    suspend fun getTimetable(
        @Path("route_id") routeId: String,
        @Path("direction") direction: String,
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<ResponseBody>

    @GET("opendata/fare_table/{route_id}")
    @Headers("Accept: text/csv, text/plain, */*")
    suspend fun getFareTable(
        @Path("route_id") routeId: String,
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<ResponseBody>
}
