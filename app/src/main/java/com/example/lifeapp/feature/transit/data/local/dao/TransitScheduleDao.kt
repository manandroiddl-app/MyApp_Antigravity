package com.example.lifeapp.feature.transit.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.example.lifeapp.feature.transit.data.local.entity.TransitFareEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitHeadwayTimetableEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransitScheduleDao {

    @Upsert
    suspend fun upsertHeadways(entries: List<TransitHeadwayTimetableEntity>)

    @Query(
        """
        SELECT * FROM transit_headway_timetable
        WHERE operator_code = :operatorCode
          AND route_no = :routeNo
          AND bound = :bound
          AND service_type = :serviceType
        ORDER BY schedule_type ASC, entry_seq ASC
        """
    )
    fun observeHeadways(
        operatorCode: String,
        routeNo: String,
        bound: String,
        serviceType: String
    ): Flow<List<TransitHeadwayTimetableEntity>>

    @Query(
        """
        DELETE FROM transit_headway_timetable
        WHERE operator_code = :operatorCode
          AND route_no = :routeNo
          AND bound = :bound
          AND service_type = :serviceType
        """
    )
    suspend fun deleteHeadwaysByRoute(
        operatorCode: String,
        routeNo: String,
        bound: String,
        serviceType: String
    ): Int

    @Query("DELETE FROM transit_headway_timetable WHERE operator_code = :operatorCode AND synced_at < :cutoffSyncedAt")
    suspend fun deleteStaleHeadways(operatorCode: String, cutoffSyncedAt: Long): Int

    @Query("SELECT COUNT(*) FROM transit_headway_timetable WHERE operator_code = :operatorCode")
    suspend fun countHeadwaysByOperator(operatorCode: String): Int

    @Query("SELECT COUNT(*) FROM transit_headway_timetable WHERE operator_code = :operatorCode AND synced_at >= :cutoffSyncedAt")
    suspend fun countHeadwaysSyncedSince(operatorCode: String, cutoffSyncedAt: Long): Int

    @Transaction
    suspend fun replaceOperatorHeadways(
        operatorCode: String,
        entries: List<TransitHeadwayTimetableEntity>,
        cutoffSyncedAt: Long,
        minKeepRatio: Double = 0.5,
        chunkSize: Int = 500
    ): Int {
        val previousCount = countHeadwaysByOperator(operatorCode)
        val meetsThreshold = previousCount == 0 ||
            (entries.isNotEmpty() && entries.size >= (previousCount * minKeepRatio).toInt())
        if (!meetsThreshold) return -1

        entries.chunked(chunkSize).forEach { chunk ->
            upsertHeadways(chunk)
        }
        return deleteStaleHeadways(operatorCode, cutoffSyncedAt)
    }

    @Upsert
    suspend fun upsertFares(entries: List<TransitFareEntity>)

    @Query(
        """
        SELECT * FROM transit_fare
        WHERE operator_code = :operatorCode
          AND route_no = :routeNo
          AND bound = :bound
          AND service_type = :serviceType
        ORDER BY day_category ASC, ferry_type ASC, passenger_type ASC
        """
    )
    fun observeFares(
        operatorCode: String,
        routeNo: String,
        bound: String,
        serviceType: String
    ): Flow<List<TransitFareEntity>>

    @Query("DELETE FROM transit_fare WHERE operator_code = :operatorCode AND synced_at < :cutoffSyncedAt")
    suspend fun deleteStaleFares(operatorCode: String, cutoffSyncedAt: Long): Int

    @Query("SELECT COUNT(*) FROM transit_fare WHERE operator_code = :operatorCode")
    suspend fun countFaresByOperator(operatorCode: String): Int

    @Query("SELECT COUNT(*) FROM transit_fare WHERE operator_code = :operatorCode AND synced_at >= :cutoffSyncedAt")
    suspend fun countFaresSyncedSince(operatorCode: String, cutoffSyncedAt: Long): Int

    @Transaction
    suspend fun replaceOperatorFares(
        operatorCode: String,
        entries: List<TransitFareEntity>,
        cutoffSyncedAt: Long,
        minKeepRatio: Double = 0.5,
        chunkSize: Int = 500
    ): Int {
        val previousCount = countFaresByOperator(operatorCode)
        val meetsThreshold = previousCount == 0 ||
            (entries.isNotEmpty() && entries.size >= (previousCount * minKeepRatio).toInt())
        if (!meetsThreshold) return -1

        entries.chunked(chunkSize).forEach { chunk ->
            upsertFares(chunk)
        }
        return deleteStaleFares(operatorCode, cutoffSyncedAt)
    }
}
