package com.example.lifeapp.config.api

import com.google.gson.JsonObject
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.Query

interface AppConfigApiService {
    // 加入強制破快取 Header 與時間戳參數，讓 GitHub CDN 即時回傳最新 JSON
    @Headers("Cache-Control: no-cache, no-store")
    @GET("manandroiddl-app/MyApp_Antigravity/refs/heads/main/config.json")
    suspend fun getRemoteConfigRaw(@Query("t") timestamp: Long): JsonObject
}
