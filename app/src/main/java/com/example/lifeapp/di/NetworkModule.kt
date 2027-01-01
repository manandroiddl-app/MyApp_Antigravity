package com.example.lifeapp.di

import com.example.lifeapp.BuildConfig
import com.example.lifeapp.config.api.AppConfigApiService
import com.example.lifeapp.feature.traffic.data.api.TdApiService
import com.example.lifeapp.feature.transit.data.remote.ctb.CtbApiService
import com.example.lifeapp.feature.transit.data.remote.gmb.GmbApiService
import com.example.lifeapp.feature.transit.data.remote.hkkf.HkkfApiService
import com.example.lifeapp.feature.transit.data.remote.kmb.KmbApiService
import com.example.lifeapp.feature.transit.data.remote.mtr.MtrOpenDataApiService
import com.example.lifeapp.feature.transit.data.remote.nlb.NlbApiService
import com.example.lifeapp.feature.transit.data.remote.sunferry.SunFerryApiService
import com.example.lifeapp.feature.weather.data.api.HkoApiService
import com.google.gson.Gson
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.Dispatcher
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
    private const val KMB_BASE_URL = "https://data.etabus.gov.hk/"
    private const val CTB_BASE_URL = "https://rt.data.gov.hk/"
    private const val NLB_BASE_URL = "https://rt.data.gov.hk/v2/transport/nlb/"
    private const val GMB_BASE_URL = "https://data.etagmb.gov.hk/"
    private const val MTR_OPEN_DATA_BASE_URL = "https://opendata.mtr.com.hk/"
    private const val HKKF_BASE_URL = "https://www.hkkfeta.com/"
    private const val SUNFERRY_BASE_URL = "https://www.sunferry.com.hk/"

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

    @Provides
    @Singleton
    @Named("transitSync")
    fun provideTransitSyncOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 6
                }
            )
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val original = chain.request()
                val request = original.newBuilder()
                    .apply {
                        if (original.header("User-Agent") == null) {
                            header("User-Agent", "LifeApp/${BuildConfig.VERSION_NAME} (Android)")
                        }
                        if (original.header("Accept") == null) {
                            header("Accept", "application/json")
                        }
                    }
                    .build()
                chain.proceed(request)
            }
            .apply {
                if (BuildConfig.DEBUG) {
                    addInterceptor(
                        HttpLoggingInterceptor().apply {
                            // Keep BASIC so large multi-MB payloads (e.g. KMB route-stop) do not OOM.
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
    @Named("kmb")
    fun provideKmbRetrofit(
        @Named("transitSync") okHttpClient: OkHttpClient,
        gson: Gson
    ): Retrofit = buildRetrofit(KMB_BASE_URL, okHttpClient, gson)

    @Provides
    @Singleton
    @Named("ctb")
    fun provideCtbRetrofit(
        @Named("transitSync") okHttpClient: OkHttpClient,
        gson: Gson
    ): Retrofit = buildRetrofit(CTB_BASE_URL, okHttpClient, gson)

    @Provides
    @Singleton
    @Named("nlb")
    fun provideNlbRetrofit(
        @Named("transitSync") okHttpClient: OkHttpClient,
        gson: Gson
    ): Retrofit = buildRetrofit(NLB_BASE_URL, okHttpClient, gson)

    @Provides
    @Singleton
    @Named("gmb")
    fun provideGmbRetrofit(
        @Named("transitSync") okHttpClient: OkHttpClient,
        gson: Gson
    ): Retrofit = buildRetrofit(GMB_BASE_URL, okHttpClient, gson)

    @Provides
    @Singleton
    @Named("mtrOpenData")
    fun provideMtrOpenDataRetrofit(
        @Named("transitSync") okHttpClient: OkHttpClient,
        gson: Gson
    ): Retrofit = buildRetrofit(MTR_OPEN_DATA_BASE_URL, okHttpClient, gson)

    @Provides
    @Singleton
    @Named("hkkf")
    fun provideHkkfRetrofit(
        @Named("transitSync") okHttpClient: OkHttpClient,
        gson: Gson
    ): Retrofit = buildRetrofit(HKKF_BASE_URL, okHttpClient, gson)

    @Provides
    @Singleton
    @Named("sunFerry")
    fun provideSunFerryRetrofit(
        @Named("transitSync") okHttpClient: OkHttpClient,
        gson: Gson
    ): Retrofit = buildRetrofit(SUNFERRY_BASE_URL, okHttpClient, gson)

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

    @Provides
    @Singleton
    fun provideKmbApiService(@Named("kmb") retrofit: Retrofit): KmbApiService {
        return retrofit.create(KmbApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideCtbApiService(@Named("ctb") retrofit: Retrofit): CtbApiService {
        return retrofit.create(CtbApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideNlbApiService(@Named("nlb") retrofit: Retrofit): NlbApiService {
        return retrofit.create(NlbApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideGmbApiService(@Named("gmb") retrofit: Retrofit): GmbApiService {
        return retrofit.create(GmbApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideMtrOpenDataApiService(@Named("mtrOpenData") retrofit: Retrofit): MtrOpenDataApiService {
        return retrofit.create(MtrOpenDataApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideHkkfApiService(@Named("hkkf") retrofit: Retrofit): HkkfApiService {
        return retrofit.create(HkkfApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideSunFerryApiService(@Named("sunFerry") retrofit: Retrofit): SunFerryApiService {
        return retrofit.create(SunFerryApiService::class.java)
    }
}
