package com.example.lifeapp.di

import android.content.Context
import androidx.room.Room
import com.example.lifeapp.core.cache.GenericCacheDao
import com.example.lifeapp.data.local.AppDatabase
import com.example.lifeapp.feature.transit.data.local.dao.TransitBookmarkDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitOperatorDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitScheduleDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.google.gson.Gson
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideGson(): Gson = Gson()

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            "lifeapp_database"
        )
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .build()
    }

    @Provides
    fun provideGenericCacheDao(database: AppDatabase): GenericCacheDao {
        return database.genericCacheDao()
    }

    @Provides
    fun provideTransitOperatorDao(database: AppDatabase): TransitOperatorDao {
        return database.transitOperatorDao()
    }

    @Provides
    fun provideTransitRouteDao(database: AppDatabase): TransitRouteDao {
        return database.transitRouteDao()
    }

    @Provides
    fun provideTransitStopDao(database: AppDatabase): TransitStopDao {
        return database.transitStopDao()
    }

    @Provides
    fun provideTransitRouteStopDao(database: AppDatabase): TransitRouteStopDao {
        return database.transitRouteStopDao()
    }

    @Provides
    fun provideTransitBookmarkDao(database: AppDatabase): TransitBookmarkDao {
        return database.transitBookmarkDao()
    }

    @Provides
    fun provideTransitSyncStateDao(database: AppDatabase): TransitSyncStateDao {
        return database.transitSyncStateDao()
    }

    @Provides
    fun provideTransitScheduleDao(database: AppDatabase): TransitScheduleDao {
        return database.transitScheduleDao()
    }
}
