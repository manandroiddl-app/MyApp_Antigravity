package com.example.lifeapp.feature.transit.data.sync.util

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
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
}
