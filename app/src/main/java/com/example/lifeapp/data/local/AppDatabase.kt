package com.example.lifeapp.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.example.lifeapp.core.cache.GenericCacheDao
import com.example.lifeapp.core.cache.GenericCacheEntity

@Database(
    entities = [
        GenericCacheEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun genericCacheDao(): GenericCacheDao
}
