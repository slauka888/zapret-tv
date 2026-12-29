package com.zapret.tv.core

import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsUploaderNetworkTest {
    @Test
    fun identifiesDnsFailuresEvenWhenWrappedByHttpClient() {
        val error = IOException("call failed", UnknownHostException("hidden.example"))
        assertEquals(
            "Не удалось найти адрес сервера диагностики (ошибка DNS).",
            diagnosticsNetworkErrorMessage(error, viaLocalProxy = false)
        )
    }

    @Test
    fun identifiesTlsFailures() {
        assertEquals(
            "Не удалось установить защищённое TLS-соединение с сервером диагностики.",
            diagnosticsNetworkErrorMessage(SSLHandshakeException("handshake failed"), viaLocalProxy = false)
        )
    }

    @Test
    fun distinguishesTimeoutThroughLocalBypassProxy() {
        assertEquals(
            "Истекло время ожидания ответа через прокси ByeDPI.",
            diagnosticsNetworkErrorMessage(IOException("call failed", SocketTimeoutException()), viaLocalProxy = true)
        )
    }

    @Test
    fun identifiesUnavailableLocalProxy() {
        assertEquals(
            "Не удалось подключиться к локальному SOCKS5-прокси ByeDPI. Проверьте, что обход запущен.",
            diagnosticsNetworkErrorMessage(ConnectException("refused"), viaLocalProxy = true)
        )
    }

    @Test
    fun identifiesInterruptedConnection() {
        assertEquals(
            "Сетевое соединение с сервером диагностики было прервано.",
            diagnosticsNetworkErrorMessage(SocketException("reset"), viaLocalProxy = false)
        )
    }
}
