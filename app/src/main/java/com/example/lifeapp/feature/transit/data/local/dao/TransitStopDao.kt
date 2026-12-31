package com.example.lifeapp.feature.transit.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.example.lifeapp.feature.transit.data.local.entity.TransitStopEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransitStopDao {

    @Upsert
    suspend fun upsertAll(stops: List<TransitStopEntity>)

    @Query("SELECT COUNT(*) FROM transit_stop WHERE operator_code = :operatorCode")
    suspend fun countByOperator(operatorCode: String): Int

    @Query("SELECT COUNT(*) FROM transit_stop WHERE operator_code = :operatorCode AND synced_at >= :cutoffSyncedAt")
    suspend fun countSyncedSince(operatorCode: String, cutoffSyncedAt: Long): Int

    @Query("SELECT stop_id FROM transit_stop WHERE operator_code = :operatorCode")
    suspend fun getExistingStopIds(operatorCode: String): List<String>

    @Query("SELECT * FROM transit_stop WHERE operator_code = :operatorCode AND stop_id = :stopId LIMIT 1")
    suspend fun getStop(operatorCode: String, stopId: String): TransitStopEntity?

    @Query("SELECT * FROM transit_stop WHERE operator_code = :operatorCode AND stop_code = :stopCode LIMIT 1")
    suspend fun getStopByCode(operatorCode: String, stopCode: String): TransitStopEntity?

    @Query(
        """
        SELECT * FROM transit_stop
        WHERE enabled = 1 AND (name_tc LIKE '%' || :keyword || '%' OR name_en LIKE '%' || :keyword || '%')
        ORDER BY name_tc ASC, operator_code ASC
        LIMIT :limit
        """
    )
    fun searchByName(keyword: String, limit: Int = 50): Flow<List<TransitStopEntity>>

    @Query("UPDATE transit_stop SET enabled = 0 WHERE operator_code = :operatorCode AND synced_at < :cutoffSyncedAt")
    suspend fun setDisabledByStaleSync(operatorCode: String, cutoffSyncedAt: Long): Int

    @Query("DELETE FROM transit_stop WHERE operator_code = :operatorCode AND synced_at < :cutoffSyncedAt")
    suspend fun deleteStaleByOperator(operatorCode: String, cutoffSyncedAt: Long): Int

    /**
     * Atomically replaces an operator's stops inside a single transaction.
     * By default soft-disables stale stops to preserve logical references.
     * Returns affected stale row count, or -1 if skipped by the safety threshold.
     */
    @Transaction
    suspend fun replaceOperatorStops(
        operatorCode: String,
        stops: List<TransitStopEntity>,
        cutoffSyncedAt: Long,
        hardDeleteStale: Boolean = false,
        minKeepRatio: Double = 0.5,
        chunkSize: Int = 500
    ): Int {
        val previousCount = countByOperator(operatorCode)
        val meetsThreshold = previousCount == 0 ||
            (stops.isNotEmpty() && stops.size >= (previousCount * minKeepRatio).toInt())
        if (!meetsThreshold) return -1

        stops.chunked(chunkSize).forEach { chunk ->
            upsertAll(chunk)
        }
        return if (hardDeleteStale) {
            deleteStaleByOperator(operatorCode, cutoffSyncedAt)
        } else {
            setDisabledByStaleSync(operatorCode, cutoffSyncedAt)
        }
    }
}
