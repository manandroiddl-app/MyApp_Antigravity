package com.example.lifeapp.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.lifeapp.core.cache.GenericCacheDao
import com.example.lifeapp.core.cache.GenericCacheEntity
import com.example.lifeapp.feature.transit.data.local.dao.TransitBookmarkDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitOperatorDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitScheduleDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.example.lifeapp.feature.transit.data.local.entity.TransitBookmarkEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitFareEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitHeadwayTimetableEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitOperatorEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitSyncStateEntity

@Database(
    entities = [
        GenericCacheEntity::class,
        TransitOperatorEntity::class,
        TransitRouteEntity::class,
        TransitStopEntity::class,
        TransitRouteStopEntity::class,
        TransitBookmarkEntity::class,
        TransitSyncStateEntity::class,
        TransitHeadwayTimetableEntity::class,
        TransitFareEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun genericCacheDao(): GenericCacheDao
    abstract fun transitOperatorDao(): TransitOperatorDao
    abstract fun transitRouteDao(): TransitRouteDao
    abstract fun transitStopDao(): TransitStopDao
    abstract fun transitRouteStopDao(): TransitRouteStopDao
    abstract fun transitBookmarkDao(): TransitBookmarkDao
    abstract fun transitSyncStateDao(): TransitSyncStateDao
    abstract fun transitScheduleDao(): TransitScheduleDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. transit_operator
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transit_operator` (
                        `operator_code` TEXT NOT NULL,
                        `mode` TEXT NOT NULL,
                        `name_tc` TEXT NOT NULL,
                        `name_en` TEXT NOT NULL,
                        `website_url` TEXT,
                        `sort_order` INTEGER NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`operator_code`)
                    )
                    """.trimIndent()
                )

                // 2. transit_route
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transit_route` (
                        `operator_code` TEXT NOT NULL,
                        `route_no` TEXT NOT NULL,
                        `bound` TEXT NOT NULL,
                        `service_type` TEXT NOT NULL,
                        `mode` TEXT NOT NULL,
                        `region` TEXT,
                        `api_route_id` TEXT,
                        `api_bound` TEXT,
                        `line_ref` TEXT,
                        `orig_tc` TEXT NOT NULL,
                        `orig_en` TEXT NOT NULL,
                        `dest_tc` TEXT NOT NULL,
                        `dest_en` TEXT NOT NULL,
                        `desc_tc` TEXT,
                        `desc_en` TEXT,
                        `remarks_tc` TEXT,
                        `remarks_en` TEXT,
                        `is_circular` INTEGER NOT NULL,
                        `is_overnight` INTEGER NOT NULL,
                        `is_special` INTEGER NOT NULL,
                        `search_key` TEXT NOT NULL,
                        `sort_key` TEXT NOT NULL,
                        `source_timestamp` TEXT,
                        `synced_at` INTEGER NOT NULL,
                        PRIMARY KEY(`operator_code`, `route_no`, `bound`, `service_type`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_route_operator_search` ON `transit_route` (`operator_code`, `search_key`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_route_mode_sort` ON `transit_route` (`mode`, `sort_key`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_route_operator_region_sort` ON `transit_route` (`operator_code`, `region`, `sort_key`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_route_synced_at` ON `transit_route` (`synced_at`)")

                // 3. transit_stop
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transit_stop` (
                        `operator_code` TEXT NOT NULL,
                        `stop_id` TEXT NOT NULL,
                        `stop_code` TEXT,
                        `mode` TEXT NOT NULL,
                        `name_tc` TEXT NOT NULL,
                        `name_en` TEXT NOT NULL,
                        `location_tc` TEXT,
                        `location_en` TEXT,
                        `lat` REAL,
                        `lng` REAL,
                        `enabled` INTEGER NOT NULL,
                        `remarks_tc` TEXT,
                        `remarks_en` TEXT,
                        `source_timestamp` TEXT,
                        `synced_at` INTEGER NOT NULL,
                        PRIMARY KEY(`operator_code`, `stop_id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_stop_operator_stop_code` ON `transit_stop` (`operator_code`, `stop_code`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_stop_name_tc` ON `transit_stop` (`name_tc`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_stop_name_en` ON `transit_stop` (`name_en`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_stop_lat_lng` ON `transit_stop` (`lat`, `lng`)")

                // 4. transit_route_stop
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transit_route_stop` (
                        `operator_code` TEXT NOT NULL,
                        `route_no` TEXT NOT NULL,
                        `bound` TEXT NOT NULL,
                        `service_type` TEXT NOT NULL,
                        `seq` INTEGER NOT NULL,
                        `stop_id` TEXT NOT NULL,
                        `stop_name_override_tc` TEXT,
                        `stop_name_override_en` TEXT,
                        `fare_weekday` REAL,
                        `fare_holiday` REAL,
                        `observe_only` INTEGER NOT NULL,
                        `source_timestamp` TEXT,
                        `synced_at` INTEGER NOT NULL,
                        PRIMARY KEY(`operator_code`, `route_no`, `bound`, `service_type`, `seq`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_route_stop_operator_stop` ON `transit_route_stop` (`operator_code`, `stop_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_route_stop_synced_at` ON `transit_route_stop` (`synced_at`)")

                // 5. transit_bookmark
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transit_bookmark` (
                        `bookmark_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `bookmark_type` TEXT NOT NULL,
                        `operator_code` TEXT NOT NULL,
                        `route_no` TEXT NOT NULL,
                        `bound` TEXT NOT NULL,
                        `service_type` TEXT NOT NULL,
                        `stop_id` TEXT NOT NULL,
                        `seq` INTEGER NOT NULL,
                        `custom_label` TEXT,
                        `snapshot_dest_tc` TEXT,
                        `snapshot_stop_name_tc` TEXT,
                        `sort_order` INTEGER NOT NULL,
                        `created_at` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `idx_transit_bookmark_unique_target` ON `transit_bookmark` (`operator_code`, `route_no`, `bound`, `service_type`, `stop_id`, `seq`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_bookmark_order` ON `transit_bookmark` (`sort_order`, `created_at`)")

                // 6. transit_sync_state
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transit_sync_state` (
                        `operator_code` TEXT NOT NULL,
                        `dataset` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `last_success_at` INTEGER,
                        `last_attempt_at` INTEGER,
                        `remote_timestamp` TEXT,
                        `etag` TEXT,
                        `row_count` INTEGER NOT NULL,
                        `last_error` TEXT,
                        PRIMARY KEY(`operator_code`, `dataset`)
                    )
                    """.trimIndent()
                )

                // 7. transit_headway_timetable
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transit_headway_timetable` (
                        `operator_code` TEXT NOT NULL,
                        `route_no` TEXT NOT NULL,
                        `bound` TEXT NOT NULL,
                        `service_type` TEXT NOT NULL,
                        `schedule_type` TEXT NOT NULL,
                        `entry_seq` INTEGER NOT NULL,
                        `weekday_mask` INTEGER,
                        `is_public_holiday` INTEGER,
                        `start_time` TEXT NOT NULL,
                        `end_time` TEXT,
                        `freq_min` INTEGER,
                        `freq_max` INTEGER,
                        `remarks_tc` TEXT,
                        `remarks_en` TEXT,
                        `synced_at` INTEGER NOT NULL,
                        PRIMARY KEY(`operator_code`, `route_no`, `bound`, `service_type`, `schedule_type`, `entry_seq`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_headway_timetable_synced_at` ON `transit_headway_timetable` (`synced_at`)")

                // 8. transit_fare
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transit_fare` (
                        `operator_code` TEXT NOT NULL,
                        `route_no` TEXT NOT NULL,
                        `bound` TEXT NOT NULL,
                        `service_type` TEXT NOT NULL,
                        `passenger_type` TEXT NOT NULL,
                        `ferry_type` TEXT NOT NULL,
                        `day_category` TEXT NOT NULL,
                        `fare_hkd` REAL NOT NULL,
                        `remarks_tc` TEXT,
                        `remarks_en` TEXT,
                        `synced_at` INTEGER NOT NULL,
                        PRIMARY KEY(`operator_code`, `route_no`, `bound`, `service_type`, `passenger_type`, `ferry_type`, `day_category`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_transit_fare_synced_at` ON `transit_fare` (`synced_at`)")
            }
        }
    }
}
