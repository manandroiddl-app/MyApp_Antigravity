package com.example.lifeapp.core.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Periodic polling helper that triggers silent refreshes on a fixed delay after each completion.
 */
class AutoRefreshDelegate(
    private val scope: CoroutineScope,
    private val intervalMillis: Long = 60000L,
    private val onRefresh: suspend () -> Unit
) {
    private var job: Job? = null

    fun start() {
        stop()
        job = scope.launch {
            while (isActive) {
                delay(intervalMillis)
                if (!isActive) break
                try {
                    onRefresh()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep the periodic polling loop alive across transient refresh errors.
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
