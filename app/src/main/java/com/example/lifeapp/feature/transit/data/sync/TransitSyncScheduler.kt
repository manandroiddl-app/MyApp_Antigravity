package com.example.lifeapp.feature.transit.data.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules background Transit catalog sync jobs via WorkManager so syncing continues
 * reliably when the user switches apps and automatically resumes after offline periods
 * or process restarts (Option A).
 */
@Singleton
open class TransitSyncScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }

    open fun enqueueManualSync(mode: SyncMode = SyncMode.FULL_REFRESH) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val inputData = workDataOf(
            TransitSyncWorker.KEY_SYNC_MODE to mode.name
        )

        val request = OneTimeWorkRequestBuilder<TransitSyncWorker>()
            .setConstraints(constraints)
            .setInputData(inputData)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
            .addTag(WORK_TAG_SYNC)
            .build()

        workManager.enqueueUniqueWork(
            WORK_NAME_MANUAL,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    open fun observeManualSyncWorkInfo(): Flow<List<WorkInfo>> {
        return workManager.getWorkInfosForUniqueWorkFlow(WORK_NAME_MANUAL)
    }

    open suspend fun hasActiveSyncWork(): Boolean {
        return try {
            val infos = workManager.getWorkInfosForUniqueWork(WORK_NAME_MANUAL).get()
            infos.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val WORK_NAME_MANUAL = "TransitSyncWorker_Manual"
        const val WORK_TAG_SYNC = "transit_catalog_sync"
    }
}
