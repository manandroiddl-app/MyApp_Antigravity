package com.example.lifeapp.core.util

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Shared date/time formatting helpers for consistent display across all screens.
 */
object DateTimeUtils {

    private val DISPLAY_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd HH:mm:ss")

    private val HK_ZONE: ZoneId = ZoneId.of("Asia/Hong_Kong")

    /**
     * Returns the current time formatted as `yyyyMMdd HH:mm:ss` (24-hour clock).
     */
    fun nowFormatted(zoneId: ZoneId = HK_ZONE): String {
        return LocalDateTime.now(zoneId).format(DISPLAY_FORMATTER)
    }

    /**
     * Formats an epoch millisecond timestamp as `yyyyMMdd HH:mm:ss` (24-hour clock).
     */
    fun formatEpochMillis(epochMillis: Long, zoneId: ZoneId = HK_ZONE): String {
        return Instant.ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .toLocalDateTime()
            .format(DISPLAY_FORMATTER)
    }

    /**
     * Formats a refresh timestamp with the standard UI prefix (e.g. `更新: 20261215 00:20:35`).
     */
    fun formatRefreshLabel(formattedTime: String): String {
        return "更新: $formattedTime"
    }
}
