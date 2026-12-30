package com.example.lifeapp.feature.transit.data.sync.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates per-caller and per-host concurrency limits and retries transient errors
 * (403 / 429 / 5xx / IOException) with exponential or linear backoff while respecting
 * the HTTP `Retry-After` header.
 *
 * Uses two-level gating (`limiterKey` -> `host`) so:
 * - A lower-concurrency caller (e.g., CTB cool-down pass = 2, NLB = 3) is strictly enforced
 *   even after a higher-concurrency caller already used the same host.
 * - Multiple operators sharing a host (e.g., CTB + NLB on `rt.data.gov.hk`) never exceed
 *   the combined host ceiling and never permanently shrink each other's concurrency.
 */
@Singleton
class RateLimitedExecutor @Inject constructor() {

    private val bucketGates = ConcurrentHashMap<String, ConcurrencyGate>()
    private val hostGates = ConcurrentHashMap<String, ConcurrencyGate>()

    /**
     * Cancellation-safe dynamic concurrency gate.
     * Supports raising or lowering the limit at runtime without leaking permits.
     */
    private class ConcurrencyGate(initialLimit: Int) {
        private val mutex = Mutex()
        private var limit: Int = initialLimit.coerceAtLeast(1)
        private var inFlight: Int = 0
        private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

        suspend fun updateLimit(newLimit: Int, allowDecrease: Boolean) {
            val toWake = mutableListOf<CompletableDeferred<Unit>>()
            mutex.withLock {
                val coerced = newLimit.coerceAtLeast(1)
                limit = if (allowDecrease) coerced else maxOf(limit, coerced)
                drainWaitersLocked(toWake)
            }
            toWake.forEach { it.complete(Unit) }
        }

        suspend fun acquire() {
            val waiter = mutex.withLock {
                if (inFlight < limit && waiters.isEmpty()) {
                    inFlight++
                    return
                }
                CompletableDeferred<Unit>().also { waiters.addLast(it) }
            }
            try {
                waiter.await()
            } catch (e: CancellationException) {
                val toWake = mutableListOf<CompletableDeferred<Unit>>()
                mutex.withLock {
                    if (!waiters.remove(waiter)) {
                        // Permit was already granted to this waiter just before cancellation.
                        inFlight = (inFlight - 1).coerceAtLeast(0)
                        drainWaitersLocked(toWake)
                    }
                }
                toWake.forEach { it.complete(Unit) }
                throw e
            }
        }

        suspend fun release() {
            val toWake = mutableListOf<CompletableDeferred<Unit>>()
            mutex.withLock {
                inFlight = (inFlight - 1).coerceAtLeast(0)
                drainWaitersLocked(toWake)
            }
            toWake.forEach { it.complete(Unit) }
        }

        private fun drainWaitersLocked(toWake: MutableList<CompletableDeferred<Unit>>) {
            while (inFlight < limit && waiters.isNotEmpty()) {
                val next = waiters.removeFirst()
                if (next.isActive) {
                    inFlight++
                    toWake.add(next)
                }
            }
        }
    }

    suspend fun <T> execute(
        host: String,
        maxConcurrency: Int = 3,
        limiterKey: String? = null,
        hostMaxConcurrency: Int? = null,
        maxAttempts: Int = 4,
        baseDelayMs: Long = 500L,
        maxDelayMs: Long = 15_000L,
        retryStatusCodes: Set<Int> = DEFAULT_RETRY_STATUS_CODES,
        linearBackoff: Boolean = false,
        onRetry: (suspend (attempt: Int, statusCode: Int, waitMs: Long) -> Unit)? = null,
        block: suspend () -> Response<T>
    ): Response<T> {
        val coercedCallLimit = maxConcurrency.coerceAtLeast(1)
        val effectiveBucketKey = limiterKey ?: "$host#$coercedCallLimit"
        val effectiveHostLimit = (hostMaxConcurrency ?: coercedCallLimit).coerceAtLeast(coercedCallLimit)

        val bucketGate = bucketGates.computeIfAbsent(effectiveBucketKey) {
            ConcurrencyGate(coercedCallLimit)
        }
        if (limiterKey != null) {
            bucketGate.updateLimit(coercedCallLimit, allowDecrease = true)
        }

        val hostGate = hostGates.computeIfAbsent(host) {
            ConcurrencyGate(effectiveHostLimit)
        }
        hostGate.updateLimit(effectiveHostLimit, allowDecrease = false)

        // Strict acquisition order: bucketGate -> hostGate (released in reverse) prevents deadlock.
        bucketGate.acquire()
        try {
            hostGate.acquire()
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
                hostGate.release()
            }
        } finally {
            bucketGate.release()
        }
    }

    companion object {
        // Aligned across transit operators (KMB/CTB/NLB): covers Azure/CloudFront throttling and transient 5xx.
        val DEFAULT_RETRY_STATUS_CODES: Set<Int> = setOf(403, 429, 500, 502, 503, 504)
    }
}
