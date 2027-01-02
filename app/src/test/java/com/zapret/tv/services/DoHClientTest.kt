package com.zapret.tv.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

class DoHClientTest {
    private class FakeDoH(private val handler: (ByteArray) -> ByteArray) : AutoCloseable {
        val requests = AtomicInteger(0)
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val thread = Thread({ serve() }, "fake-doh").apply {
            isDaemon = true
            start()
        }

        fun url(): String = "http://127.0.0.1:${server.localPort}/dns-query"

        private fun serve() {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                socket.use { s ->
                    try {
                        val input = s.getInputStream()
                        val headerBytes = ByteArrayOutputStream()
                        var matched = 0
                        while (true) {
                            val b = input.read()
                            if (b < 0) break
                            headerBytes.write(b)
                            matched = when {
                                matched == 0 && b == 13 -> 1
                                matched == 1 && b == 10 -> 2
                                matched == 2 && b == 13 -> 3
                                matched == 3 && b == 10 -> 4
                                b == 13 -> 1
                                else -> 0
                            }
                            if (matched == 4) break
                        }
                        val lines = headerBytes.toString("ISO-8859-1").split("\r\n")
                        val method = lines.firstOrNull()?.split(" ")?.firstOrNull() ?: ""
                        val length = lines.drop(1)
                            .firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                        val body = ByteArray(length)
                        var read = 0
                        while (read < length) {
                            val n = input.read(body, read, length - read)
                            if (n < 0) break
                            read += n
                        }
                        requests.incrementAndGet()
                        val out = s.getOutputStream()
                        if (method != "POST") {
                            out.write(
                                "HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                    .toByteArray()
                            )
                        } else {
                            val response = handler(body.copyOf(read))
                            out.write(
                                ("HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/dns-message\r\n" +
                                    "Content-Length: ${response.size}\r\n" +
                                    "Connection: close\r\n\r\n").toByteArray()
                            )
                            out.write(response)
                        }
                        out.flush()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        override fun close() {
            try {
                server.close()
            } catch (_: Exception) {
            }
            thread.interrupt()
        }
    }

    private fun dnsAnswer(query: ByteArray, ip: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(query, 0, query.size)
        val head = out.toByteArray()
        head[2] = (head[2].toInt() or 0x80).toByte()
        head[6] = 0
        head[7] = 1
        val result = ByteArrayOutputStream()
        result.write(head)
        result.write(0xC0)
        result.write(0x0C)
        result.write(0x00); result.write(0x01)
        result.write(0x00); result.write(0x01)
        result.write(0x00); result.write(0x00); result.write(0x00); result.write(60)
        result.write(0x00); result.write(ip.size)
        result.write(ip)
        return result.toByteArray()
    }

    @Test
    fun fallsBackToNextProviderWhenResponseIsInvalid() {
        FakeDoH { ByteArray(0) }.use { invalid ->
            FakeDoH { query -> dnsAnswer(query, byteArrayOf(1, 2, 3, 4)) }.use { valid ->
                val client = DoHClient(
                    providers = listOf(
                        DoHClient.Provider(invalid.url(), null),
                        DoHClient.Provider(valid.url(), null)
                    ),
                    socksProxyHost = null
                )
                val addresses = client.lookup("www.youtube.com")
                assertEquals(listOf(InetAddress.getByName("1.2.3.4")), addresses)
                assertEquals(1, invalid.requests.get())
                assertEquals(1, valid.requests.get())
            }
        }
    }

    @Test
    fun directFallbackWorksWhenSocksProxyIsUnavailable() {
        val deadPort = ServerSocket(0).use { it.localPort }
        FakeDoH { query -> dnsAnswer(query, byteArrayOf(142.toByte(), 251.toByte(), 156.toByte(), 4)) }.use { server ->
            val client = DoHClient(
                providers = listOf(DoHClient.Provider(server.url(), null)),
                socksProxyHost = "127.0.0.1",
                socksProxyPort = deadPort
            )
            val response = client.resolve(DnsWire.buildQuery("www.youtube.com"))
            assertNotNull(response)
            assertEquals(
                listOf(InetAddress.getByName("142.251.156.4")),
                DnsWire.parseAddresses(response!!)
            )
            assertEquals(1, server.requests.get())
        }
    }
}
