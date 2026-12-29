package com.zapret.tv.core

import com.zapret.tv.data.ServiceProbeSummary
import com.zapret.tv.data.StrategyResult

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.junit.Assert.assertEquals
import org.junit.Test

class StrategyTesterDiagnosticsTest {
    @Test
    fun strategyWithOnlyNonYoutubeSuccessCannotWinWhenYoutubeIsEnabled() {
        val result = StrategyResult(
            strategyId = "s47", passed = 2, total = 10, avgMs = 1200, score = 200000L,
            updatedAt = 1L,
            serviceResults = mapOf(
                "youtube" to ServiceProbeSummary("YouTube", 0, 6, 5000, -5000L),
                "discord" to ServiceProbeSummary("Discord", 2, 2, 300, 999700L)
            )
        )
        assertEquals(false, qualifiesForStrategySelection(result, requireYoutube = true))
        assertEquals(true, qualifiesForStrategySelection(result, requireYoutube = false))
    }

    @Test
    fun strategyCanWinWhenAtLeastOneYoutubeProbeSucceeds() {
        val result = StrategyResult(
            strategyId = "yt-ok", passed = 1, total = 6, avgMs = 600, score = 100L,
            updatedAt = 1L,
            serviceResults = mapOf("youtube" to ServiceProbeSummary("YouTube", 1, 6, 600, 166066L))
        )
        assertEquals(true, qualifiesForStrategySelection(result, requireYoutube = true))
    }

    @Test
    fun classifiesDnsFailureWithoutUsingExceptionMessage() {
        assertEquals("dns", classifyProbeFailure(UnknownHostException("private.example"), "connect"))
    }

    @Test
    fun distinguishesConnectAndReadTimeouts() {
        val error = SocketTimeoutException("private host timed out")
        assertEquals("connect_timeout", classifyProbeFailure(error, "connect"))
        assertEquals("read_timeout", classifyProbeFailure(error, "read"))
    }

    @Test
    fun classifiesTlsAndConnectionFailures() {
        assertEquals("tls", classifyProbeFailure(SSLException("certificate details"), "connect"))
        assertEquals("connection_refused", classifyProbeFailure(ConnectException("127.0.0.1"), "connect"))
    }
}
