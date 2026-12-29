package com.zapret.tv.core

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.junit.Assert.assertEquals
import org.junit.Test

class StrategyTesterDiagnosticsTest {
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
