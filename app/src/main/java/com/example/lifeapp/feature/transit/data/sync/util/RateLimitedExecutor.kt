package com.example.lifeapp.feature.transit.data.sync.util

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates per-host concurrency limits and retries transient errors (429 / 503 / IOException)
 * with exponential backoff while respecting the HTTP `Retry-After` header.
 */
@Singleton
class RateLimitedExecutor @Inject constructor() {

    private val hostSemaphores = ConcurrentHashMap<String, Semaphore>()

    suspend fun <T> execute(
        host: String,
        maxConcurrency: Int = 3,
        maxAttempts: Int = 4,
        baseDelayMs: Long = 500L,
        block: suspend () -> Response<T>
    ): Response<T> {
        val semaphore = hostSemaphores.computeIfAbsent(host) { Semaphore(maxConcurrency) }
        semaphore.acquire()
        try {
            var attempt = 0
            while (true) {
                attempt++
                try {
                    val response = block()
                    val code = response.code()
                    val shouldRetry = (code == 429 || code == 503) && attempt < maxAttempts
                    if (!shouldRetry) return response

                    val retryAfterSeconds = response.headers()["Retry-After"]?.toLongOrNull()
                    val waitMs = if (retryAfterSeconds != null && retryAfterSeconds > 0) {
                        retryAfterSeconds * 1000L
                    } else {
                        baseDelayMs * (1L shl (attempt - 1))
                    }
                    delay(waitMs.coerceAtMost(15_000L))
                } catch (e: IOException) {
                    if (attempt >= maxAttempts) throw e
                    delay((baseDelayMs * (1L shl (attempt - 1))).coerceAtMost(15_000L))
                }
            }
        } finally {
            semaphore.release()
        }
    }
}
