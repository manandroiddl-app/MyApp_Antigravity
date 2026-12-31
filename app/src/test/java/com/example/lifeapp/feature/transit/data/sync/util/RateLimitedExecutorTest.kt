package com.example.lifeapp.feature.transit.data.sync.util

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class RateLimitedExecutorTest {

    @Test
    fun `lower limiterKey concurrency is enforced even after higher host concurrency`() = runBlocking {
        val executor = RateLimitedExecutor()
        val host = "rt.data.gov.hk"

        // First call establishes host ceiling of 6.
        executor.execute(
            host = host,
            maxConcurrency = 6,
            limiterKey = "CTB:main",
            hostMaxConcurrency = 6
        ) {
            Response.success("warm")
        }

        // Subsequent cool-down call on the same host must stay capped at 2.
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        (1..10).map {
            async {
                executor.execute(
                    host = host,
                    maxConcurrency = 2,
                    limiterKey = "CTB:cooldown",
                    hostMaxConcurrency = 6
                ) {
                    val now = active.incrementAndGet()
                    peak.accumulateAndGet(now, ::maxOf)
                    delay(30)
                    active.decrementAndGet()
                    Response.success("ok")
                }
            }
        }.awaitAll()

        assertTrue("Expected cool-down peak <= 2, got ${peak.get()}", peak.get() <= 2)
    }

    @Test
    fun `shared host ceiling is not shrunk by first operator with lower concurrency`() = runBlocking {
        val executor = RateLimitedExecutor()
        val host = "shared.example.com"

        // NLB warms host with its own cap of 3 while allowing host ceiling of 6.
        executor.execute(
            host = host,
            maxConcurrency = 3,
            limiterKey = "NLB:main",
            hostMaxConcurrency = 6
        ) {
            Response.success("nlb-warm")
        }

        val ctbActive = AtomicInteger(0)
        val ctbPeak = AtomicInteger(0)
        val nlbActive = AtomicInteger(0)
        val nlbPeak = AtomicInteger(0)
        val totalActive = AtomicInteger(0)
        val totalPeak = AtomicInteger(0)

        val ctbJobs = (1..12).map {
            async {
                executor.execute(
                    host = host,
                    maxConcurrency = 6,
                    limiterKey = "CTB:main",
                    hostMaxConcurrency = 6
                ) {
                    ctbPeak.accumulateAndGet(ctbActive.incrementAndGet(), ::maxOf)
                    totalPeak.accumulateAndGet(totalActive.incrementAndGet(), ::maxOf)
                    delay(40)
                    totalActive.decrementAndGet()
                    ctbActive.decrementAndGet()
                    Response.success("ctb")
                }
            }
        }
        val nlbJobs = (1..12).map {
            async {
                executor.execute(
                    host = host,
                    maxConcurrency = 3,
                    limiterKey = "NLB:main",
                    hostMaxConcurrency = 6
                ) {
                    nlbPeak.accumulateAndGet(nlbActive.incrementAndGet(), ::maxOf)
                    totalPeak.accumulateAndGet(totalActive.incrementAndGet(), ::maxOf)
                    delay(40)
                    totalActive.decrementAndGet()
                    nlbActive.decrementAndGet()
                    Response.success("nlb")
                }
            }
        }
        (ctbJobs + nlbJobs).awaitAll()

        assertTrue("Expected NLB peak <= 3, got ${nlbPeak.get()}", nlbPeak.get() <= 3)
        assertTrue("Expected combined host peak <= 6, got ${totalPeak.get()}", totalPeak.get() <= 6)
        assertTrue("Expected CTB to exceed NLB cap of 3, got ${ctbPeak.get()}", ctbPeak.get() > 3)
    }

    @Test
    fun `first call without hostMaxConcurrency raises host gate for later higher-concurrency caller`() = runBlocking {
        val executor = RateLimitedExecutor()
        val host = "dynamic.example.com"

        executor.execute(host = host, maxConcurrency = 2) {
            Response.success("first")
        }

        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        (1..12).map {
            async {
                executor.execute(host = host, maxConcurrency = 5) {
                    peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                    delay(40)
                    active.decrementAndGet()
                    Response.success("second")
                }
            }
        }.awaitAll()

        assertTrue("Expected peak > 2 and <= 5, got ${peak.get()}", peak.get() in 3..5)
    }

    @Test
    fun `sleeping retry releases gate so healthy request proceeds immediately`() = runBlocking {
        val executor = RateLimitedExecutor()
        val host = "release-on-backoff.example.com"
        val healthyCompletedBeforeRetry = AtomicBoolean(false)
        val firstAttemptFailed = AtomicInteger(0)

        val slowJob = async {
            executor.execute(
                host = host,
                maxConcurrency = 1,
                maxAttempts = 2,
                baseDelayMs = 250L,
                maxDelayMs = 250L
            ) {
                if (firstAttemptFailed.getAndIncrement() == 0) {
                    throw IOException("transient timeout")
                }
                Response.success("recovered")
            }
        }

        // Wait until first attempt fails and enters backoff delay.
        while (firstAttemptFailed.get() == 0) {
            delay(5)
        }
        delay(15)

        val fastResponse = executor.execute(
            host = host,
            maxConcurrency = 1,
            maxAttempts = 1
        ) {
            healthyCompletedBeforeRetry.set(true)
            Response.success("fast")
        }

        assertEquals("fast", fastResponse.body())
        assertTrue(
            "Expected healthy request to finish while failing request slept in IOException backoff",
            healthyCompletedBeforeRetry.get()
        )
        assertEquals("recovered", slowJob.await().body())
    }

    @Test
    fun `429 triggers shared host cooldown for concurrent caller`() = runBlocking {
        val executor = RateLimitedExecutor()
        val host = "shared-throttle.example.com"
        val firstHit = AtomicInteger(0)
        var secondElapsedMs = 0L

        val throttledJob = async {
            executor.execute(
                host = host,
                maxConcurrency = 2,
                limiterKey = "opA",
                hostMaxConcurrency = 2,
                maxAttempts = 2,
                baseDelayMs = 200L,
                maxDelayMs = 200L
            ) {
                if (firstHit.getAndIncrement() == 0) {
                    Response.error<String>(429, "too many".toResponseBody("text/plain".toMediaType()))
                } else {
                    Response.success("ok-a")
                }
            }
        }

        while (firstHit.get() == 0) {
            delay(5)
        }
        delay(20)

        val start = System.currentTimeMillis()
        val peerResponse = executor.execute(
            host = host,
            maxConcurrency = 2,
            limiterKey = "opB",
            hostMaxConcurrency = 2,
            maxAttempts = 1
        ) {
            Response.success("ok-b")
        }
        secondElapsedMs = System.currentTimeMillis() - start

        assertEquals("ok-b", peerResponse.body())
        assertEquals("ok-a", throttledJob.await().body())
        assertTrue(
            "Expected peer caller to respect host 429 cooldown (>= 120ms), got ${secondElapsedMs}ms",
            secondElapsedMs >= 120L
        )
    }

    @Test
    fun `non-retryable 404 returns immediately without retry`() = runBlocking {
        val executor = RateLimitedExecutor()
        val attempts = AtomicInteger(0)

        val response = executor.execute(
            host = "not-found.example.com",
            maxConcurrency = 1,
            maxAttempts = 4,
            baseDelayMs = 500L
        ) {
            attempts.incrementAndGet()
            Response.error<String>(404, "missing".toResponseBody("text/plain".toMediaType()))
        }

        assertEquals(404, response.code())
        assertEquals(1, attempts.get())
    }

    @Test
    fun `computeBackoffMs applies jitter within bounds and respects maxDelayMs`() {
        val executor = RateLimitedExecutor()
        repeat(50) {
            val waitMs = executor.computeBackoffMs(
                attempt = 1,
                baseDelayMs = 30_000L,
                maxDelayMs = 32_000L,
                linearBackoff = true,
                retryAfterSeconds = null,
                jitterMaxMs = 5_000L
            )
            assertTrue("Expected waitMs in 30000..32000, got $waitMs", waitMs in 30_000L..32_000L)
        }
    }

    @Test
    fun `computeBackoffMs ignores jitter when Retry-After header is provided`() {
        val executor = RateLimitedExecutor()
        repeat(20) {
            val waitMs = executor.computeBackoffMs(
                attempt = 1,
                baseDelayMs = 30_000L,
                maxDelayMs = 60_000L,
                linearBackoff = true,
                retryAfterSeconds = 12L,
                jitterMaxMs = 5_000L
            )
            assertEquals(12_000L, waitMs)
        }
    }
}
