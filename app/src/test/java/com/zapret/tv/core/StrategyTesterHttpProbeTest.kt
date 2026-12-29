package com.zapret.tv.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategyTesterHttpProbeTest {
    @Test
    fun acceptsNoContentHealthChecks() {
        assertTrue(isSuccessfulHttpProbe(204, 0))
        assertTrue(isSuccessfulHttpProbe(205, 0))
    }

    @Test
    fun requiresContentForOrdinarySuccessfulResponses() {
        assertTrue(isSuccessfulHttpProbe(200, 1))
        assertTrue(isSuccessfulHttpProbe(206, 1024))
        assertFalse(isSuccessfulHttpProbe(200, 0))
    }

    @Test
    fun rejectsHttpErrorsAsSuccessfulStrategies() {
        assertFalse(isSuccessfulHttpProbe(301, 128))
        assertFalse(isSuccessfulHttpProbe(304, 0))
        assertFalse(isSuccessfulHttpProbe(404, 0))
        assertFalse(isSuccessfulHttpProbe(404, 256))
        assertFalse(isSuccessfulHttpProbe(500, 64))
    }
}
