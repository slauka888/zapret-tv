package com.zapret.tv.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategyProbeTest {

    @Test
    fun rejectsHttpErrorsEvenWhenTheyHaveBodies() {
        assertFalse(StrategyTester.isProbeSuccessful(403, 4096, 4096))
        assertFalse(StrategyTester.isProbeSuccessful(404, 4096, 4096))
        assertFalse(StrategyTester.isProbeSuccessful(500, 4096, 4096))
    }

    @Test
    fun requiresBodyWhenContentLengthIsUnknownOrZero() {
        assertFalse(StrategyTester.isProbeSuccessful(200, 0, -1))
        assertFalse(StrategyTester.isProbeSuccessful(200, 512, -1))
        assertFalse(StrategyTester.isProbeSuccessful(200, 0, 0))
        assertTrue(StrategyTester.isProbeSuccessful(200, 1024, -1))
    }

    @Test
    fun acceptsCompleteCappedBodyAndNoContentResponse() {
        assertTrue(StrategyTester.isProbeSuccessful(200, 64 * 1024L, 200 * 1024L))
        assertTrue(StrategyTester.isProbeSuccessful(206, 2048, -1))
        assertTrue(StrategyTester.isProbeSuccessful(204, 0, 0))
    }
}
