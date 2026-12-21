package com.example.lifeapp.di

import com.example.lifeapp.BuildConfig
import com.example.lifeapp.config.api.AppConfigApiService
import com.example.lifeapp.feature.traffic.data.api.TdApiService
import com.example.lifeapp.feature.weather.data.api.HkoApiService
import com.google.gson.Gson
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    private const val CONFIG_BASE_URL = "https://raw.githubusercontent.com/"
    private const val HKO_BASE_URL = "https://data.weather.gov.hk/"
    private const val TD_BASE_URL = "https://resource.data.one.gov.hk/"

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .apply {
                if (BuildConfig.DEBUG) {
                    addInterceptor(
                        HttpLoggingInterceptor().apply {
                            level = HttpLoggingInterceptor.Level.BASIC
                        }
                    )
                }
            }
            .build()
    }

    private fun buildRetrofit(
        baseUrl: String,
        okHttpClient: OkHttpClient,
        gson: Gson
    ): Retrofit {
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
    }

    @Provides
    @Singleton
    @Named("config")
    fun provideConfigRetrofit(okHttpClient: OkHttpClient, gson: Gson): Retrofit =
        buildRetrofit(CONFIG_BASE_URL, okHttpClient, gson)

    @Provides
    @Singleton
    @Named("hko")
    fun provideHkoRetrofit(okHttpClient: OkHttpClient, gson: Gson): Retrofit =
        buildRetrofit(HKO_BASE_URL, okHttpClient, gson)

    @Provides
    @Singleton
    @Named("td")
    fun provideTdRetrofit(okHttpClient: OkHttpClient, gson: Gson): Retrofit =
        buildRetrofit(TD_BASE_URL, okHttpClient, gson)

    @Provides
    @Singleton
    fun provideAppConfigApiService(@Named("config") retrofit: Retrofit): AppConfigApiService {
        return retrofit.create(AppConfigApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideHkoApiService(@Named("hko") retrofit: Retrofit): HkoApiService {
        return retrofit.create(HkoApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideTdApiService(@Named("td") retrofit: Retrofit): TdApiService {
        return retrofit.create(TdApiService::class.java)
    }
}
