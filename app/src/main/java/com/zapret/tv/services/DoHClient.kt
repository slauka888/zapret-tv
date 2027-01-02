package com.zapret.tv.services

import android.util.Log
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * DNS-over-HTTPS клиент (RFC 8484).
 * Отправляет бинарный DNS-пакет (wire format) через HTTP POST.
 *
 * Провайдеры перебираются по кругу с запоминанием последнего успешного.
 * Если задан локальный SOCKS5-прокси, каждый провайдер сначала пробуется
 * через него, а затем напрямую. Прямой запрос безопасен: пакет приложения
 * исключён из собственного VpnService через addDisallowedApplication, поэтому
 * DoH продолжает работать, даже если выбранная стратегия ByeDPI ломает
 * HTTPS к DNS-провайдеру.
 */
class DoHClient(
    private val providers: List<Provider> = DEFAULT_PROVIDERS,
    private val socksProxyHost: String? = "127.0.0.1",
    private val socksProxyPort: Int = 1080
) {
    data class Provider(val url: String, val bootstrapIp: String?)

    private val dnsMediaType = "application/dns-message".toMediaType()
    private val preferredProvider = AtomicInteger(0)

    private val proxyClients: List<OkHttpClient>? =
        if (socksProxyHost != null) providers.map { buildClient(it, useProxy = true) } else null
    private val directClients: List<OkHttpClient> = providers.map { buildClient(it, useProxy = false) }

    private fun buildClient(provider: Provider, useProxy: Boolean): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .callTimeout(1500, TimeUnit.MILLISECONDS)
            .connectTimeout(1000, TimeUnit.MILLISECONDS)
            .readTimeout(1200, TimeUnit.MILLISECONDS)
            .writeTimeout(1200, TimeUnit.MILLISECONDS)
        if (useProxy && socksProxyHost != null) {
            builder.proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(socksProxyHost, socksProxyPort)))
        }
        if (provider.bootstrapIp != null) {
            builder.dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    listOf(InetAddress.getByName(provider.bootstrapIp))
            })
        }
        return builder.build()
    }

    /**
     * Отправляет DNS-запрос (wire format) через DoH и возвращает ответ (wire format).
     */
    fun resolve(rawDnsQuery: ByteArray): ByteArray? {
        if (providers.isEmpty() || rawDnsQuery.size < 12) return null
        val count = providers.size
        val start = Math.floorMod(preferredProvider.get(), count)
        for (offset in 0 until count) {
            val index = (start + offset) % count
            val provider = providers[index]
            val attempts = ArrayList<OkHttpClient>(2)
            val proxy = proxyClients
            if (proxy != null) attempts.add(proxy[index])
            attempts.add(directClients[index])
            for ((attemptIndex, client) in attempts.withIndex()) {
                val via = if (proxyClients != null && attemptIndex == 0) "proxy" else "direct"
                val response = execute(client, provider, rawDnsQuery)
                if (response != null) {
                    preferredProvider.set(index)
                    return response
                }
                if (providers.size > 1 || proxyClients != null) {
                    Log.d("DoHClient", "DoH provider #$index via $via failed")
                }
            }
        }
        return null
    }

    /** Resolve IPv4 addresses for [hostname] through DoH, or return an empty list. */
    fun lookup(hostname: String): List<InetAddress> {
        val query = try {
            DnsWire.buildQuery(hostname)
        } catch (_: Exception) {
            return emptyList()
        }
        val response = resolve(query) ?: return emptyList()
        return DnsWire.parseAddresses(response)
    }

    private fun execute(client: OkHttpClient, provider: Provider, rawDnsQuery: ByteArray): ByteArray? {
        val request = Request.Builder()
            .url(provider.url)
            .post(rawDnsQuery.toRequestBody(dnsMediaType))
            .header("Accept", "application/dns-message")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val bytes = response.body?.bytes() ?: return null
                if (bytes.size < 12) return null
                if (bytes[0] != rawDnsQuery[0] || bytes[1] != rawDnsQuery[1]) return null
                if ((bytes[2].toInt() and 0x80) == 0) return null
                bytes
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        val DEFAULT_PROVIDERS = listOf(
            Provider("https://cloudflare-dns.com/dns-query", "1.1.1.1"),
            Provider("https://dns.google/dns-query", "8.8.8.8"),
            Provider("https://dns.adguard-dns.com/dns-query", "94.140.14.14")
        )
    }
}
