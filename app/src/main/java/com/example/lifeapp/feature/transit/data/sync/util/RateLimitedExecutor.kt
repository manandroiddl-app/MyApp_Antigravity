package com.example.lifeapp.feature.transit.data.sync.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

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
 * - Gates are released while sleeping during retry backoff so a single slow/failing call
 *   never stalls healthy requests, while host-level `cooldownUntilMs` coordinates pauses
 *   across all callers on a throttled host (403 / 429 / `Retry-After`).
 */
@Singleton
class RateLimitedExecutor @Inject constructor() {

    private val bucketGates = ConcurrentHashMap<String, ConcurrencyGate>()
    private val hostGates = ConcurrentHashMap<String, ConcurrencyGate>()
    private val hostCooldownUntilMs = ConcurrentHashMap<String, AtomicLong>()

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

    private suspend fun awaitHostCooldown(host: String) {
        val tracker = hostCooldownUntilMs[host] ?: return
        while (true) {
            val remainingMs = tracker.get() - System.currentTimeMillis()
            if (remainingMs <= 0L) return
            delay(remainingMs)
        }
    }

    private fun recordHostCooldown(host: String, waitMs: Long) {
        if (waitMs <= 0L) return
        val targetUntil = System.currentTimeMillis() + waitMs
        val tracker = hostCooldownUntilMs.computeIfAbsent(host) { AtomicLong(0L) }
        tracker.accumulateAndGet(targetUntil, ::maxOf)
    }

    internal fun computeBackoffMs(
        attempt: Int,
        baseDelayMs: Long,
        maxDelayMs: Long,
        linearBackoff: Boolean,
        retryAfterSeconds: Long? = null,
        jitterMaxMs: Long = 0L
    ): Long {
        val rawWaitMs = if (retryAfterSeconds != null && retryAfterSeconds > 0L) {
            retryAfterSeconds * 1000L
        } else {
            val base = if (linearBackoff) {
                baseDelayMs * attempt
            } else {
                val shift = (attempt - 1).coerceAtMost(20)
                baseDelayMs * (1L shl shift)
            }
            val jitter = if (jitterMaxMs > 0L) Random.nextLong(0L, jitterMaxMs + 1L) else 0L
            base + jitter
        }
        return rawWaitMs.coerceAtMost(maxDelayMs)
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
        jitterMaxMs: Long = 0L,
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

        var attempt = 0
        while (true) {
            attempt++
            awaitHostCooldown(host)

            var outcome: Response<T>? = null
            var retryWaitMs: Long? = null
            var retryStatusCode = 0

            // Strict acquisition order: bucketGate -> hostGate (released in reverse) prevents deadlock.
            // Both gates are released BEFORE sleeping in retry backoff so other callers stay unblocked.
            bucketGate.acquire()
            try {
                hostGate.acquire()
                try {
                    try {
                        val response = block()
                        val code = response.code()
                        val shouldRetry = code in retryStatusCodes && attempt < maxAttempts
                        if (!shouldRetry) {
                            outcome = response
                        } else {
                            val retryAfterSeconds = response.headers()["Retry-After"]?.trim()?.toLongOrNull()
                            val waitMs = computeBackoffMs(
                                attempt = attempt,
                                baseDelayMs = baseDelayMs,
                                maxDelayMs = maxDelayMs,
                                linearBackoff = linearBackoff,
                                retryAfterSeconds = retryAfterSeconds,
                                jitterMaxMs = jitterMaxMs
                            )
                            if (code == 403 || code == 429 || (retryAfterSeconds != null && retryAfterSeconds > 0L)) {
                                recordHostCooldown(host, waitMs)
                            }
                            retryStatusCode = code
                            retryWaitMs = waitMs
                        }
                    } catch (e: IOException) {
                        if (attempt >= maxAttempts) throw e
                        val waitMs = computeBackoffMs(
                            attempt = attempt,
                            baseDelayMs = baseDelayMs,
                            maxDelayMs = maxDelayMs,
                            linearBackoff = linearBackoff,
                            jitterMaxMs = jitterMaxMs
                        )
                        retryStatusCode = -1
                        retryWaitMs = waitMs
                    }
                } finally {
                    hostGate.release()
                }
            } finally {
                bucketGate.release()
            }

            if (outcome != null) return outcome
            val waitMs = retryWaitMs ?: error("Expected retryWaitMs when outcome is null")
            onRetry?.invoke(attempt, retryStatusCode, waitMs)
            delay(waitMs)
        }
    }

    companion object {
        // Aligned across transit operators (KMB/CTB/NLB): covers Azure/CloudFront throttling and transient 5xx.
        val DEFAULT_RETRY_STATUS_CODES: Set<Int> = setOf(403, 429, 500, 502, 503, 504)
    }
}
