package com.example.lifeapp.feature.transit.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.example.lifeapp.feature.transit.data.local.entity.TransitSyncStateEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransitSyncStateDao {

    @Query("SELECT * FROM transit_sync_state ORDER BY operator_code ASC, dataset ASC")
    fun observeAll(): Flow<List<TransitSyncStateEntity>>

    @Query("SELECT * FROM transit_sync_state WHERE operator_code = :operatorCode AND dataset = :dataset LIMIT 1")
    suspend fun get(operatorCode: String, dataset: String): TransitSyncStateEntity?

    @Query("SELECT * FROM transit_sync_state WHERE operator_code = :operatorCode ORDER BY dataset ASC")
    suspend fun getByOperator(operatorCode: String): List<TransitSyncStateEntity>

    @Upsert
    suspend fun upsert(state: TransitSyncStateEntity)

    @Upsert
    suspend fun upsertAll(states: List<TransitSyncStateEntity>)

    @Query("SELECT MAX(last_success_at) FROM transit_sync_state WHERE status = 'SUCCESS'")
    suspend fun getLatestSuccessTimestamp(): Long?

    @Query("SELECT DISTINCT operator_code FROM transit_sync_state WHERE status = 'FAILED'")
    suspend fun getFailedOperatorCodes(): List<String>

    @Query(
        """
        UPDATE transit_sync_state
        SET status = 'FAILED',
            last_error = COALESCE(NULLIF(last_error, ''), :reason)
        WHERE status = 'SYNCING'
        """
    )
    suspend fun markStaleSyncingAsFailed(reason: String): Int
}
