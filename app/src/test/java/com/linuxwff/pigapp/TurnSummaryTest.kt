package com.linuxwff.pigapp

import org.junit.Assert.assertEquals
import org.junit.Test

class TurnSummaryTest {
    @Test
    fun speedUsesGenerationTimeWhenAvailable() {
        val summary = TurnSummary(durationMs = 10_000, steps = 2, outputTokens = 500, generationMs = 2_000)
        assertEquals(250.0, summary.tokensPerSecond, 0.001)
    }

    @Test
    fun speedFallsBackToWallTime() {
        val summary = TurnSummary(durationMs = 4_000, steps = 1, outputTokens = 100, generationMs = 0)
        assertEquals(25.0, summary.tokensPerSecond, 0.001)
    }

    @Test
    fun zeroTokensHasZeroSpeed() {
        val summary = TurnSummary(durationMs = 4_000, steps = 2, outputTokens = 0, generationMs = 0)
        assertEquals(0.0, summary.tokensPerSecond, 0.001)
    }
}
