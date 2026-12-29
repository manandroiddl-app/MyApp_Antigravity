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
        maxDelayMs: Long = 15_000L,
        retryStatusCodes: Set<Int> = DEFAULT_RETRY_STATUS_CODES,
        linearBackoff: Boolean = false,
        onRetry: (suspend (attempt: Int, statusCode: Int, waitMs: Long) -> Unit)? = null,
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
                    val shouldRetry = code in retryStatusCodes && attempt < maxAttempts
                    if (!shouldRetry) return response

                    val retryAfterSeconds = response.headers()["Retry-After"]?.toLongOrNull()
                    val rawWaitMs = if (retryAfterSeconds != null && retryAfterSeconds > 0) {
                        retryAfterSeconds * 1000L
                    } else if (linearBackoff) {
                        baseDelayMs * attempt
                    } else {
                        baseDelayMs * (1L shl (attempt - 1))
                    }
                    val waitMs = rawWaitMs.coerceAtMost(maxDelayMs)
                    onRetry?.invoke(attempt, code, waitMs)
                    delay(waitMs)
                } catch (e: IOException) {
                    if (attempt >= maxAttempts) throw e
                    val rawWaitMs = if (linearBackoff) {
                        baseDelayMs * attempt
                    } else {
                        baseDelayMs * (1L shl (attempt - 1))
                    }
                    val waitMs = rawWaitMs.coerceAtMost(maxDelayMs)
                    onRetry?.invoke(attempt, -1, waitMs)
                    delay(waitMs)
                }
            }
        } finally {
            semaphore.release()
        }
    }

    companion object {
        // Aligned across transit operators (KMB/CTB): covers Azure/CloudFront throttling and transient 5xx.
        val DEFAULT_RETRY_STATUS_CODES: Set<Int> = setOf(403, 429, 500, 502, 503, 504)
    }
}
