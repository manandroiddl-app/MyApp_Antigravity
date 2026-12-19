package com.example.lifeapp.core.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Periodic polling helper that triggers silent refreshes on a fixed delay after each completion.
 */
class AutoRefreshDelegate(
    private val scope: CoroutineScope,
    private val intervalMillis: Long = 60000L,
    private val onError: ((Exception) -> Unit)? = null,
    private val onRefresh: suspend () -> Unit
) {
    init {
        require(intervalMillis > 0L) {
            "intervalMillis must be positive, was $intervalMillis"
        }
    }

    private var job: Job? = null
    private val refreshMutex = Mutex()

    fun start() {
        stop()
        job = scope.launch {
            while (isActive) {
                delay(intervalMillis)
                if (!isActive) break
                try {
                    refreshMutex.withLock {
                        onRefresh()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Keep the periodic polling loop alive across transient refresh errors.
                    onError?.invoke(e)
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
