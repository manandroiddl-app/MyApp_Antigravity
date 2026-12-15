package com.example.lifeapp.core.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Periodic polling helper that triggers silent refreshes on a fixed interval.
 */
class AutoRefreshDelegate(
    private val scope: CoroutineScope,
    private val intervalMillis: Long = 60000L,
    private val onRefresh: () -> Unit
) {
    private var job: Job? = null

    fun start() {
        stop()
        job = scope.launch {
            while (isActive) {
                delay(intervalMillis)
                onRefresh()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
