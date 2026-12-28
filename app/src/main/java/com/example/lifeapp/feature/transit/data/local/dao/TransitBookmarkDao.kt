package com.example.lifeapp.feature.transit.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.lifeapp.feature.transit.data.local.entity.TransitBookmarkEntity
import com.example.lifeapp.feature.transit.data.local.model.BookmarkWithDetails
import kotlinx.coroutines.flow.Flow

@Dao
interface TransitBookmarkDao {

    @Query("SELECT * FROM transit_bookmark ORDER BY sort_order ASC, created_at ASC")
    fun observeAll(): Flow<List<TransitBookmarkEntity>>

    @Query(
        """
        SELECT
            b.bookmark_id AS bookmark_id,
            b.bookmark_type AS bookmark_type,
            b.operator_code AS operator_code,
            b.route_no AS route_no,
            b.bound AS bound,
            b.service_type AS service_type,
            b.stop_id AS stop_id,
            b.seq AS seq,
            b.custom_label AS custom_label,
            b.sort_order AS sort_order,
            b.created_at AS created_at,
            r.mode AS mode,
            r.api_route_id AS api_route_id,
            r.api_bound AS api_bound,
            r.orig_tc AS orig_tc,
            r.orig_en AS orig_en,
            r.dest_tc AS dest_tc,
            r.dest_en AS dest_en,
            s.stop_code AS stop_code,
            COALESCE(rs.stop_name_override_tc, s.name_tc) AS stop_name_tc,
            COALESCE(rs.stop_name_override_en, s.name_en) AS stop_name_en,
            b.snapshot_dest_tc AS snapshot_dest_tc,
            b.snapshot_stop_name_tc AS snapshot_stop_name_tc
        FROM transit_bookmark b
        LEFT JOIN transit_route r
            ON b.operator_code = r.operator_code
            AND b.route_no = r.route_no
            AND b.bound = r.bound
            AND b.service_type = r.service_type
        LEFT JOIN transit_route_stop rs
            ON b.operator_code = rs.operator_code
            AND b.route_no = rs.route_no
            AND b.bound = rs.bound
            AND b.service_type = rs.service_type
            AND b.seq = rs.seq
        LEFT JOIN transit_stop s
            ON b.operator_code = s.operator_code
            AND b.stop_id = s.stop_id
        ORDER BY b.sort_order ASC, b.created_at ASC
        """
    )
    fun observeAllWithDetails(): Flow<List<BookmarkWithDetails>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(bookmark: TransitBookmarkEntity): Long

    @Query("DELETE FROM transit_bookmark WHERE bookmark_id = :bookmarkId")
    suspend fun deleteById(bookmarkId: Long)

    @Update
    suspend fun updateSortOrders(items: List<TransitBookmarkEntity>)

    @Query("UPDATE transit_bookmark SET custom_label = :label WHERE bookmark_id = :bookmarkId")
    suspend fun updateCustomLabel(bookmarkId: Long, label: String?)

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM transit_bookmark
            WHERE operator_code = :operatorCode
              AND route_no = :routeNo
              AND bound = :bound
              AND service_type = :serviceType
              AND stop_id = :stopId
              AND seq = :seq
        )
        """
    )
    fun exists(
        operatorCode: String,
        routeNo: String,
        bound: String,
        serviceType: String,
        stopId: String,
        seq: Int
    ): Flow<Boolean>
}
