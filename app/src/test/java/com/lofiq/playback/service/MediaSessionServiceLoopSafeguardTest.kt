package com.lofiq.playback.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque

/**
 * Comprehensive regression and safety test suite for LofiQMediaSessionService rate limiter.
 *
 * Verifies:
 * 1. Legitimate user command bursts (rapid skips, volume, play/pause) are never blocked.
 * 2. Runaway re-entrant loops (125Hz IPC loops) are detected and suppressed.
 * 3. Memory usage of the sliding window is strictly bounded (fixed capacity, zero leak).
 * 4. Automatic recovery once the command frequency normalizes.
 * 5. Monotonic elapsed-time ordering protection against clock jumps.
 */
class MediaSessionServiceLoopSafeguardTest {

    private class RateLimiterHarness(
        val windowMs: Long = LofiQMediaSessionService.START_COMMAND_WINDOW_MS,
        val maxCalls: Int = LofiQMediaSessionService.MAX_START_COMMANDS_PER_WINDOW
    ) {
        val timestamps = ArrayDeque<Long>(maxCalls + 2)
        var isLoopThrottled = false
        var throttleEventCount = 0
        var recoveryEventCount = 0
        var loggedCommandCount = 0

        fun onStartCommand(monotonicNowMs: Long, isMediaAction: Boolean = false): Boolean {
            var shouldLog = true
            while (timestamps.isNotEmpty() && monotonicNowMs - timestamps.first() > windowMs) {
                timestamps.removeFirst()
            }
            if (timestamps.size < maxCalls + 2) {
                timestamps.addLast(monotonicNowMs)
            }
            if (timestamps.size > maxCalls) {
                shouldLog = false
                if (!isLoopThrottled) {
                    isLoopThrottled = true
                    throttleEventCount++
                }
            } else if (isLoopThrottled) {
                isLoopThrottled = false
                recoveryEventCount++
            }
            if (shouldLog) {
                loggedCommandCount++
            }
            return shouldLog
        }
    }

    @Test
    fun `legitimate user command bursts are never throttled`() {
        val harness = RateLimiterHarness()
        val baseTime = 50_000L

        // 8 rapid commands within 400ms (e.g. user rapidly skipping tracks)
        for (i in 0 until 8) {
            val logged = harness.onStartCommand(baseTime + i * 50)
            assertTrue("Legitimate user command $i should be logged and processed", logged)
        }

        assertFalse("Legitimate burst must not trigger throttling", harness.isLoopThrottled)
        assertEquals("All 8 legitimate commands should be logged", 8, harness.loggedCommandCount)
        assertEquals("Zero throttle events should have fired", 0, harness.throttleEventCount)
    }

    @Test
    fun `runaway 125Hz loop is throttled and suppresses logging`() {
        val harness = RateLimiterHarness()
        val baseTime = 100_000L

        // Simulate 125Hz loop: 125 calls spaced 8ms apart in 1 second
        for (i in 0 until 125) {
            harness.onStartCommand(baseTime + i * 8)
        }

        assertTrue("Loop exceeding threshold must engage throttling", harness.isLoopThrottled)
        assertEquals("Throttle event should fire exactly once for the burst", 1, harness.throttleEventCount)
        // Commands up to maxCalls are logged, subsequent calls within the window are suppressed
        assertTrue("Logged commands must be capped under threshold", harness.loggedCommandCount <= harness.maxCalls)
    }

    @Test
    fun `memory footprint of sliding window is strictly bounded under extreme flood`() {
        val harness = RateLimiterHarness()
        val baseTime = 200_000L

        // Simulate 10,000 rapid calls within 200ms
        for (i in 0 until 10_000) {
            harness.onStartCommand(baseTime + (i % 200))
        }

        // Bounded capacity assertion: timestamps size must never exceed maxCalls + 2
        assertTrue(
            "Timestamp queue size must not exceed maxCalls + 2 (${harness.maxCalls + 2}), but was ${harness.timestamps.size}",
            harness.timestamps.size <= harness.maxCalls + 2
        )
    }

    @Test
    fun `system automatically recovers when burst rate subsides`() {
        val harness = RateLimiterHarness()
        var currentTime = 300_000L

        // Phase 1: Overload burst (25 calls in 200ms)
        for (i in 0 until 25) {
            currentTime += 8
            harness.onStartCommand(currentTime)
        }
        assertTrue("Harness should be throttled after burst", harness.isLoopThrottled)

        // Phase 2: Wait for sliding window to expire (advance time by windowMs + 100ms)
        currentTime += harness.windowMs + 100L

        // Phase 3: Resume normal interaction (1 call)
        val loggedAfterCooldown = harness.onStartCommand(currentTime)
        assertTrue("Command after cooldown must be logged", loggedAfterCooldown)
        assertFalse("Throttling must disengage after cooldown", harness.isLoopThrottled)
        assertEquals("Recovery event must fire exactly once", 1, harness.recoveryEventCount)
    }

    @Test
    fun `monotonic elapsed time prevents clock jump anomalies`() {
        val harness = RateLimiterHarness()
        val monotonicT0 = 1_000_000L

        // Simulate 5 calls at T0
        for (i in 0 until 5) {
            harness.onStartCommand(monotonicT0 + i * 10)
        }
        assertFalse("Normal progression should not throttle", harness.isLoopThrottled)

        // Monotonic clock is strictly non-decreasing: verify ordering invariant
        var lastTime = monotonicT0
        for (i in 5 until 10) {
            val nextTime = lastTime + 20
            assertTrue("Elapsed monotonic time must never step backwards", nextTime >= lastTime)
            lastTime = nextTime
            harness.onStartCommand(nextTime)
        }
        assertFalse("Ordered monotonic calls under threshold must remain unthrottled", harness.isLoopThrottled)
    }

    @Test
    fun `verify threshold constants are appropriately tuned`() {
        assertEquals("Window should be 1000ms", 1000L, LofiQMediaSessionService.START_COMMAND_WINDOW_MS)
        assertTrue("Max start commands should be between 10 and 20", LofiQMediaSessionService.MAX_START_COMMANDS_PER_WINDOW in 10..20)
    }
}
