package com.zapret.tv.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsLoggerTest {

    @Test
    fun redactsNetworkIdentifiersAndSecrets() {
        val value = DiagnosticsLogger.redactDetails(
            "peer=192.0.2.10 url=https://example.com/watch?v=abc token=secret123 " +
                "ssid=HomeWifi api.example.net"
        )
        assertFalse(value.contains("192.0.2.10"))
        assertFalse(value.contains("https://"))
        assertFalse(value.contains("secret123"))
        assertFalse(value.contains("HomeWifi"))
        assertFalse(value.contains("api.example.net"))
        assertTrue(value.contains("<ip>"))
        assertTrue(value.contains("<url>"))
        assertTrue(value.contains("<redacted>"))
        assertTrue(value.contains("<host>"))
    }

    @Test
    fun truncatesLongDiagnosticsDetails() {
        val value = DiagnosticsLogger.redactDetails("x".repeat(900))
        assertTrue(value.length <= 512)
    }
}
