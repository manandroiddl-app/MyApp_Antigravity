package com.example.lifeapp.feature.transit.data.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException

/**
 * Background HiltWorker executing Transit catalog sync under a `dataSync` Foreground Service
 * notification so Android does not freeze or drop sockets when the user switches apps.
 *
 * Returns [Result.retry] (capped at [MAX_AUTO_RETRY_ATTEMPTS] extra runs) when connectivity
 * drops or the OS interrupts the run mid-sync (Option A).
 */
@HiltWorker
class TransitSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val transitSyncManager: TransitSyncManager
) : CoroutineWorker(appContext, workerParams) {

    private var lastNotificationUpdateMs = 0L

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return createForegroundInfo("準備同步交通資料...")
    }

    override suspend fun doWork(): Result {
        val modeName = inputData.getString(KEY_SYNC_MODE)
        val mode = SyncMode.entries.firstOrNull { it.name == modeName } ?: SyncMode.FULL_REFRESH

        ensureNotificationChannel()
        trySetForeground("準備同步交通資料...", force = true)

        return try {
            val outcome = transitSyncManager.runSync(
                mode = mode,
                onNotificationProgress = { text, force ->
                    notifyProgress(text, force = force)
                }
            )

            when (outcome) {
                SyncRunOutcome.SUCCESS -> Result.success()
                SyncRunOutcome.ALREADY_RUNNING -> Result.success()
                SyncRunOutcome.RETRYABLE_OFFLINE -> {
                    if (runAttemptCount < MAX_AUTO_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure()
                    }
                }
                SyncRunOutcome.PARTIAL_OR_FAILED -> Result.failure()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (runAttemptCount < MAX_AUTO_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }

    private suspend fun trySetForeground(statusText: String, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotificationUpdateMs < NOTIFICATION_THROTTLE_MS) return
        lastNotificationUpdateMs = now
        try {
            setForeground(createForegroundInfo(statusText))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // On Android 12+ background retries, ForegroundServiceStartNotAllowedException
            // may be thrown; continue running safely as standard WorkManager work.
        }
    }

    private fun notifyProgress(statusText: String, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotificationUpdateMs < NOTIFICATION_THROTTLE_MS) return
        lastNotificationUpdateMs = now
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE)
            as? NotificationManager ?: return
        try {
            manager.notify(NOTIFICATION_ID, buildNotification(statusText))
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted on Android 13+; background sync continues normally.
        }
    }

    private fun createForegroundInfo(statusText: String): ForegroundInfo {
        ensureNotificationChannel()
        val notification = buildNotification(statusText)

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(statusText: String): android.app.Notification {
        val launchIntent = applicationContext.packageManager
            .getLaunchIntentForPackage(applicationContext.packageName)
        val contentPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                applicationContext,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("交通工具資料同步中")
            .setContentText(statusText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(statusText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(0, 0, true)
            .apply {
                if (contentPendingIntent != null) {
                    setContentIntent(contentPendingIntent)
                }
            }
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE)
                as? NotificationManager ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "交通資料同步",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "在背景下載並更新交通路線與車站資料時顯示進度"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    companion object {
        const val KEY_SYNC_MODE = "KEY_SYNC_MODE"
        const val CHANNEL_ID = "transit_sync_channel"
        const val NOTIFICATION_ID = 4102
        // Initial run + up to 2 extra automatic WorkManager attempts (Option A).
        const val MAX_AUTO_RETRY_ATTEMPTS = 2
        private const val NOTIFICATION_THROTTLE_MS = 1_000L
    }
}
