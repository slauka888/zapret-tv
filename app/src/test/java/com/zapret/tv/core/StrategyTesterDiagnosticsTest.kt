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
    fun youtubeCdnSummaryIsReadableWithoutOpeningDiagnosticLogs() {
        assertEquals(
            "YouTube CDN: HTTP 2/4, без HTTP-ответа 2; коды: 200×1, 404×1",
            formatYoutubeCdnSummary(4, 2, mapOf(404 to 1, 200 to 1))
        )
        assertEquals("", formatYoutubeCdnSummary(0, 0, emptyMap()))
    }

    @Test
    fun googlevideoHostsAreDiagnosticOnlyAndClearlyLabeled() {
        assertEquals(true, isYoutubeCdnDiagnosticTarget("rr1---sn-4axm-n8vs.googlevideo.com"))
        assertEquals(true, isYoutubeCdnDiagnosticTarget("https://manifest.googlevideo.com/"))
        assertEquals(false, isYoutubeCdnDiagnosticTarget("youtube.com"))
        assertEquals(
            "2:cdn_http_404",
            formatProbeTargetOutcome(2, false, 404, "http_status", "http_error", diagnosticOnly = true)
        )
    }

    @Test
    fun anyHttpStatusMeansTransportReachedButNotNecessarilyServiceSuccess() {
        assertEquals(true, isHttpResponseReachable(404))
        assertEquals(true, isHttpResponseReachable(405))
        assertEquals(true, isHttpResponseReachable(204))
        assertEquals(false, isHttpResponseReachable(null))
        assertEquals(false, isHttpResponseReachable(0))
    }

    @Test
    fun perTargetDiagnosticsDistinguishReachableHttpErrorsFromTransportFailures() {
        assertEquals("1:ok", formatProbeTargetOutcome(1, true, 204, "", "pass"))
        assertEquals("2:http_404", formatProbeTargetOutcome(2, false, 404, "http_status", "http_error"))
        assertEquals("3:connect_timeout", formatProbeTargetOutcome(3, false, null, "connect_timeout", "network_error"))
        assertEquals("4:tls", formatProbeTargetOutcome(4, false, null, "tls", "network_error"))
    }

    @Test
    fun probeSchemeDiagnosticsDoNotLeakTargetHostnames() {
        assertEquals("https", probeTargetScheme("https://www.youtube.com/generate_204"))
        assertEquals("https", probeTargetScheme("youtube.com"))
        assertEquals("https", probeTargetScheme("i.ytimg.com"))
        assertEquals("http", probeTargetScheme("http://192.0.2.1/"))
        assertEquals("http", probeTargetScheme("192.0.2.1"))
        assertEquals("http", probeTargetScheme("http://192.0.2.1/"))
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
