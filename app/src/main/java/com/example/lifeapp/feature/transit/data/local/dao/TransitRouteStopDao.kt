package com.example.lifeapp.feature.transit.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteStopEntity
import com.example.lifeapp.feature.transit.data.local.model.RouteStopWithDetails
import kotlinx.coroutines.flow.Flow

@Dao
interface TransitRouteStopDao {

    @Upsert
    suspend fun upsertAll(routeStops: List<TransitRouteStopEntity>)

    @Query("SELECT COUNT(*) FROM transit_route_stop WHERE operator_code = :operatorCode")
    suspend fun countByOperator(operatorCode: String): Int

    @Query("SELECT COUNT(*) FROM transit_route_stop WHERE operator_code = :operatorCode AND synced_at >= :cutoffSyncedAt")
    suspend fun countSyncedSince(operatorCode: String, cutoffSyncedAt: Long): Int

    @Query(
        """
        SELECT
            rs.operator_code AS operator_code,
            rs.route_no AS route_no,
            rs.bound AS bound,
            rs.service_type AS service_type,
            rs.seq AS seq,
            rs.stop_id AS stop_id,
            s.stop_code AS stop_code,
            COALESCE(rs.stop_name_override_tc, s.name_tc) AS name_tc,
            COALESCE(rs.stop_name_override_en, s.name_en) AS name_en,
            s.location_tc AS location_tc,
            s.location_en AS location_en,
            s.lat AS lat,
            s.lng AS lng,
            s.enabled AS enabled,
            rs.fare_weekday AS fare_weekday,
            rs.fare_holiday AS fare_holiday,
            rs.observe_only AS observe_only
        FROM transit_route_stop rs
        LEFT JOIN transit_stop s
            ON rs.operator_code = s.operator_code AND rs.stop_id = s.stop_id
        WHERE rs.operator_code = :operatorCode
          AND rs.route_no = :routeNo
          AND rs.bound = :bound
          AND rs.service_type = :serviceType
        ORDER BY rs.seq ASC
        """
    )
    fun getRouteStopsWithInfo(
        operatorCode: String,
        routeNo: String,
        bound: String,
        serviceType: String
    ): Flow<List<RouteStopWithDetails>>

    @Query(
        """
        SELECT DISTINCT r.*
        FROM transit_route_stop rs
        INNER JOIN transit_route r
            ON rs.operator_code = r.operator_code
            AND rs.route_no = r.route_no
            AND rs.bound = r.bound
            AND rs.service_type = r.service_type
        WHERE rs.operator_code = :operatorCode
          AND rs.stop_id = :stopId
        ORDER BY r.sort_key ASC, r.bound ASC, r.service_type ASC
        """
    )
    fun observeRoutesServingStop(
        operatorCode: String,
        stopId: String
    ): Flow<List<TransitRouteEntity>>

    @Query(
        """
        DELETE FROM transit_route_stop
        WHERE operator_code = :operatorCode
          AND route_no = :routeNo
          AND bound = :bound
          AND service_type = :serviceType
        """
    )
    suspend fun deleteByRoute(
        operatorCode: String,
        routeNo: String,
        bound: String,
        serviceType: String
    ): Int

    @Query("DELETE FROM transit_route_stop WHERE operator_code = :operatorCode AND synced_at < :cutoffSyncedAt")
    suspend fun deleteStaleByOperator(operatorCode: String, cutoffSyncedAt: Long): Int

    @Transaction
    suspend fun replaceRouteStopsForRoute(
        operatorCode: String,
        routeNo: String,
        bound: String,
        serviceType: String,
        routeStops: List<TransitRouteStopEntity>
    ) {
        deleteByRoute(operatorCode, routeNo, bound, serviceType)
        if (routeStops.isNotEmpty()) {
            upsertAll(routeStops)
        }
    }

    @Transaction
    suspend fun replaceOperatorRouteStops(
        operatorCode: String,
        routeStops: List<TransitRouteStopEntity>,
        cutoffSyncedAt: Long,
        minKeepRatio: Double = 0.5,
        chunkSize: Int = 500
    ): Int {
        val previousCount = countByOperator(operatorCode)
        val meetsThreshold = previousCount == 0 ||
            (routeStops.isNotEmpty() && routeStops.size >= (previousCount * minKeepRatio).toInt())
        if (!meetsThreshold) return -1

        routeStops.chunked(chunkSize).forEach { chunk ->
            upsertAll(chunk)
        }
        return deleteStaleByOperator(operatorCode, cutoffSyncedAt)
    }
}
