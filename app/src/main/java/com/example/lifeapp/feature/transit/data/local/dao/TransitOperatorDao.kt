package com.example.lifeapp.feature.transit.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.example.lifeapp.feature.transit.data.local.entity.TransitOperatorEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransitOperatorDao {

    @Query("SELECT * FROM transit_operator ORDER BY sort_order ASC, operator_code ASC")
    fun observeAll(): Flow<List<TransitOperatorEntity>>

    @Query("SELECT * FROM transit_operator WHERE enabled = 1 ORDER BY sort_order ASC, operator_code ASC")
    fun observeEnabled(): Flow<List<TransitOperatorEntity>>

    @Query("SELECT * FROM transit_operator WHERE operator_code = :operatorCode LIMIT 1")
    suspend fun getByCode(operatorCode: String): TransitOperatorEntity?

    @Upsert
    suspend fun upsertAll(operators: List<TransitOperatorEntity>)

    @Query(
        """
        UPDATE transit_operator
        SET website_url = :websiteUrl, updated_at = :updatedAt
        WHERE operator_code = :operatorCode
        """
    )
    suspend fun updateWebsiteUrl(operatorCode: String, websiteUrl: String?, updatedAt: Long)
}
