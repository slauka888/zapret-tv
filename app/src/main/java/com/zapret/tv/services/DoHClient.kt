package com.zapret.tv.services

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * DNS-over-HTTPS клиент (RFC 8484).
 * Отправляет бинарный DNS-пакет (wire format) через HTTP POST.
 */
class DoHClient(
    private val dohUrl: String = "https://cloudflare-dns.com/dns-query",
    private val bootstrapIp: String? = "1.1.1.1",
    private val socksProxyHost: String? = "127.0.0.1",
    private val socksProxyPort: Int = 1080
) {
    private val dnsMediaType = "application/dns-message".toMediaType()

    private val client = OkHttpClient.Builder()
        .callTimeout(3500, TimeUnit.MILLISECONDS)
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(2500, TimeUnit.MILLISECONDS)
        .apply {
            // Маршрутизация DoH через локальный ByeDPI SOCKS5 (обход блокировки DoH в РФ)
            if (socksProxyHost != null) {
                proxy(java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress(socksProxyHost, socksProxyPort)))
            }
            if (bootstrapIp != null) {
                dns(object : okhttp3.Dns {
                    override fun lookup(hostname: String): List<java.net.InetAddress> {
                        return listOf(java.net.InetAddress.getByName(bootstrapIp))
                    }
                })
            }
        }
        .build()

    /**
     * Отправляет DNS-запрос (wire format) через DoH и возвращает ответ (wire format).
     */
    fun resolve(rawDnsQuery: ByteArray): ByteArray? {
        android.util.Log.d("DoHClient", "Resolving ${rawDnsQuery.size} bytes via $dohUrl (proxy=$socksProxyHost:$socksProxyPort)")
        val request = Request.Builder()
            .url(dohUrl)
            .post(rawDnsQuery.toRequestBody(dnsMediaType))
            .header("Accept", "application/dns-message")
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val bytes = response.body?.bytes()
                    bytes
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * DNS responses are returned byte-for-byte. Rewriting compressed DNS answer
     * sections can invalidate compression pointers in authority/additional records.
     * IPv6 and QUIC are handled at the TUN packet layer instead.
     */
    private fun filterDnsResponse(data: ByteArray): ByteArray {
        if (data.size < 12) return data
        // Parse header
        val qdCount = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
        val anCount = ((data[6].toInt() and 0xFF) shl 8) or (data[7].toInt() and 0xFF)
        if (anCount == 0) return data

        // Skip header (12 bytes) + question section
        var pos = 12
        for (q in 0 until qdCount) {
            // Skip name (compressed or not)
            pos = skipName(data, pos)
            pos += 4 // type + class
        }

        // Parse answer section, filter out AAAA (28) and HTTPS (65)
        val answers = mutableListOf<ByteArray>()
        var filteredCount = 0
        for (a in 0 until anCount) {
            val start = pos
            pos = skipName(data, pos)
            if (pos + 10 > data.size) break
            val type = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            val rdLength = ((data[pos + 8].toInt() and 0xFF) shl 8) or (data[pos + 9].toInt() and 0xFF)
            val recordEnd = pos + 10 + rdLength
            if (recordEnd > data.size) break
            if (type == 28 || type == 65) {
                filteredCount++
            } else {
                answers.add(data.copyOfRange(start, recordEnd))
            }
            pos = recordEnd
        }

        if (filteredCount == 0) return data

        // Rebuild response with filtered answers
        val remaining = anCount - filteredCount
        val out = java.io.ByteArrayOutputStream()
        // Header: copy first 6 bytes, update ANCOUNT
        out.write(data, 0, 6)
        out.write((remaining shr 8) and 0xFF)
        out.write(remaining and 0xFF)
        out.write(data, 8, 4) // NSCOUNT + ARCOUNT
        // Question section
        var qPos = 12
        for (q in 0 until qdCount) {
            val qStart = qPos
            qPos = skipName(data, qPos)
            qPos += 4
            out.write(data, qStart, qPos - qStart)
        }
        // Filtered answers
        for (ans in answers) {
            out.write(ans)
        }
        // Copy rest (authority + additional)
        out.write(data, pos, data.size - pos)

        android.util.Log.d("DoHClient", "Filtered $filteredCount records (AAAA/HTTPS), remaining=$remaining")
        return out.toByteArray()
    }

    private fun skipName(data: ByteArray, pos: Int): Int {
        var p = pos
        while (p < data.size) {
            val len = data[p].toInt() and 0xFF
            if (len == 0) return p + 1
            if ((len and 0xC0) == 0xC0) return p + 2 // compressed name
            p += 1 + len
        }
        return p
    }
}