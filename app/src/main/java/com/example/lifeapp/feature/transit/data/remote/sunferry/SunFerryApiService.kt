package com.example.lifeapp.feature.transit.data.remote.sunferry

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.Path

interface SunFerryApiService {

    @GET("eta/timetable/SunFerry_{slug}_timetable_cht.csv")
    @Headers("Accept: text/csv, text/plain, */*")
    suspend fun getTimetableCsv(
        @Path("slug") slug: String,
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<ResponseBody>

    @GET("eta/faretable/SunFerry_{slug}_faretable_cht.csv")
    @Headers("Accept: text/csv, text/plain, */*")
    suspend fun getFareTableCsv(
        @Path("slug") slug: String,
        @Header("If-None-Match") ifNoneMatch: String? = null
    ): Response<ResponseBody>
}
