package com.example.lifeapp.core.cache

import android.util.Log
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.reflect.Type

/**
 * Shared Room-backed JSON cache base repository for feature repositories.
 */
abstract class BaseCacheRepository<T> private constructor(
    private val genericCacheDao: GenericCacheDao,
    private val gson: Gson,
    private val cacheKey: String,
    private val type: Type,
    @Suppress("UNUSED_PARAMETER") marker: Unit
) {
    protected constructor(
        genericCacheDao: GenericCacheDao,
        gson: Gson,
        cacheKey: String,
        clazz: Class<T>
    ) : this(genericCacheDao, gson, cacheKey, clazz, Unit)

    protected constructor(
        genericCacheDao: GenericCacheDao,
        gson: Gson,
        cacheKey: String,
        type: Type
    ) : this(genericCacheDao, gson, cacheKey, type, Unit)

    internal var computeDispatcher: CoroutineDispatcher = Dispatchers.Default

    suspend fun loadFromCache(): T? {
        return try {
            val entity = genericCacheDao.getCache(cacheKey)
            if (entity != null && entity.jsonContent.isNotBlank()) {
                withContext(computeDispatcher) {
                    gson.fromJson<T>(entity.jsonContent, type)
                }
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("BaseCacheRepo", "Error reading cache for key: $cacheKey", e)
            null
        }
    }

    suspend fun saveToCache(data: T) {
        try {
            val jsonStr = withContext(computeDispatcher) {
                gson.toJson(data, type)
            }
            genericCacheDao.saveCache(
                GenericCacheEntity(cacheKey = cacheKey, jsonContent = jsonStr)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("BaseCacheRepo", "Error saving cache for key: $cacheKey", e)
        }
    }

    suspend fun getLastUpdated(): Long? {
        return try {
            genericCacheDao.getLastUpdated(cacheKey)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("BaseCacheRepo", "Error reading lastUpdated for key: $cacheKey", e)
            null
        }
    }

    suspend fun deleteCache() {
        try {
            genericCacheDao.deleteCache(cacheKey)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("BaseCacheRepo", "Error deleting cache for key: $cacheKey", e)
        }
    }
}
