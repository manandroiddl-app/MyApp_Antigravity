package com.example.lifeapp.feature.transit.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransitRouteDao {

    @Upsert
    suspend fun upsertAll(routes: List<TransitRouteEntity>)

    @Query("SELECT COUNT(*) FROM transit_route WHERE operator_code = :operatorCode")
    suspend fun countByOperator(operatorCode: String): Int

    @Query("SELECT COUNT(*) FROM transit_route WHERE operator_code = :operatorCode AND synced_at >= :cutoffSyncedAt")
    suspend fun countSyncedSince(operatorCode: String, cutoffSyncedAt: Long): Int

    @Query(
        """
        SELECT * FROM transit_route
        WHERE operator_code = :operatorCode
        ORDER BY sort_key ASC, bound ASC, service_type ASC
        """
    )
    suspend fun getRoutesByOperator(operatorCode: String): List<TransitRouteEntity>

    @Query(
        """
        SELECT * FROM transit_route
        ORDER BY sort_key ASC, operator_code ASC, bound ASC, service_type ASC
        """
    )
    fun observeAll(): Flow<List<TransitRouteEntity>>

    @Query("SELECT * FROM transit_route WHERE mode = :mode ORDER BY sort_key ASC, operator_code ASC")
    fun observeByMode(mode: String): Flow<List<TransitRouteEntity>>

    @Query("SELECT * FROM transit_route WHERE operator_code = :operatorCode ORDER BY sort_key ASC, bound ASC, service_type ASC")
    fun observeByOperator(operatorCode: String): Flow<List<TransitRouteEntity>>

    @Query(
        """
        SELECT * FROM transit_route
        WHERE operator_code = :operatorCode AND region = :region
        ORDER BY sort_key ASC, bound ASC, service_type ASC
        """
    )
    fun observeByOperatorAndRegion(operatorCode: String, region: String): Flow<List<TransitRouteEntity>>

    @Query(
        """
        SELECT * FROM transit_route
        WHERE search_key LIKE :queryUpper || '%'
        ORDER BY sort_key ASC, operator_code ASC
        LIMIT :limit
        """
    )
    fun searchByPrefix(queryUpper: String, limit: Int = 50): Flow<List<TransitRouteEntity>>

    @Query(
        """
        SELECT * FROM transit_route
        WHERE operator_code = :operatorCode
          AND route_no = :routeNo
          AND bound = :bound
          AND service_type = :serviceType
        LIMIT 1
        """
    )
    suspend fun getRoute(
        operatorCode: String,
        routeNo: String,
        bound: String,
        serviceType: String
    ): TransitRouteEntity?

    @Query("DELETE FROM transit_route WHERE operator_code = :operatorCode AND synced_at < :cutoffSyncedAt")
    suspend fun deleteStaleByOperator(operatorCode: String, cutoffSyncedAt: Long): Int

    /**
     * Atomically replaces an operator's routes with a chunked upsert and guarded stale prune.
     * Under Room WAL mode, readers continue seeing the full old snapshot until COMMIT.
     * Returns the count of deleted stale rows, or -1 if skipped by the safety threshold.
     */
    @Transaction
    suspend fun replaceOperatorRoutes(
        operatorCode: String,
        routes: List<TransitRouteEntity>,
        cutoffSyncedAt: Long,
        minKeepRatio: Double = 0.5,
        chunkSize: Int = 500
    ): Int {
        val previousCount = countByOperator(operatorCode)
        val meetsThreshold = previousCount == 0 ||
            (routes.isNotEmpty() && routes.size >= (previousCount * minKeepRatio).toInt())
        if (!meetsThreshold) return -1

        routes.chunked(chunkSize).forEach { chunk ->
            upsertAll(chunk)
        }
        return deleteStaleByOperator(operatorCode, cutoffSyncedAt)
    }
}
