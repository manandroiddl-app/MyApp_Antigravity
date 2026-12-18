package com.example.lifeapp.di

import com.example.lifeapp.config.api.AppConfigApiService
import com.example.lifeapp.feature.traffic.data.api.TdApiService
import com.example.lifeapp.feature.weather.data.api.HkoApiService
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    fun provideRetrofit(okHttpClient: OkHttpClient): Retrofit {
        return Retrofit.Builder()
            .baseUrl("https://data.weather.gov.hk/")
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    @Provides
    @Singleton
    fun provideAppConfigApiService(retrofit: Retrofit): AppConfigApiService {
        return retrofit.create(AppConfigApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideHkoApiService(retrofit: Retrofit): HkoApiService {
        return retrofit.create(HkoApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideTdApiService(retrofit: Retrofit): TdApiService {
        return retrofit.create(TdApiService::class.java)
    }
}
