package com.example.lifeapp.feature.traffic.data.api

import okhttp3.ResponseBody
import retrofit2.http.GET
import retrofit2.http.Url

interface TdApiService {
    @GET
    suspend fun getSpecialTrafficNewsXml(
        @Url url: String = "https://resource.data.one.gov.hk/td/tc/specialtrafficnews.xml"
    ): ResponseBody
}
