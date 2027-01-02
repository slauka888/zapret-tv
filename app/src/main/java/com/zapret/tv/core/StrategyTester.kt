package com.zapret.tv.core

import android.os.SystemClock
import android.util.Log
import com.zapret.tv.data.Prefs
import com.zapret.tv.data.ServiceRepository
import com.zapret.tv.data.Strategy
import com.zapret.tv.data.StrategyRepository
import com.zapret.tv.data.StrategyResult
import com.zapret.tv.services.DnsWire
import com.zapret.tv.services.DoHClient
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException

data class TestProgress(
    val index: Int,
    val total: Int,
    val strategyId: String,
    val strategyName: String,
    val phase: String,
    val best: StrategyResult?
)

data class TestOutcome(
    val bestId: String?,
    val bestName: String?,
    val tested: Int,
    val cancelled: Boolean,
    val anySuccess: Boolean
)

private data class ProbeResult(
    val index: Int,
    val passed: Boolean,
    val latencyMs: Int,
    val httpStatus: Int? = null,
    val bytesRead: Long = 0L,
    val failure: String = ""
)

/** A server response is reachable, but only 2xx + content (or 204/205) passes a probe. */
internal fun isSuccessfulHttpProbe(statusCode: Int, downloadedBytes: Long): Boolean =
    statusCode == 204 || statusCode == 205 ||
        (statusCode in 200..299 && downloadedBytes > 0L)

/**
 * Runs each enabled ByeDPI strategy through a temporary local SOCKS5 proxy.
 *
 * Every target is tested, even when the first target fails. A probe only passes
 * on a successful 2xx HTTP response (204/205 are valid empty responses) and,
 * for body responses, only after at least one byte is received. HTTP 4xx/5xx
 * responses are reachability diagnostics, not successful service checks.
 */
class StrategyTester(
    private val prefs: Prefs,
    private val strategies: StrategyRepository,
    private val services: ServiceRepository
) {
    private val TAG = "ZapretTV-Tester"

    fun run(
        cancelled: AtomicBoolean,
        onProgress: (TestProgress) -> Unit,
        onResult: (StrategyResult) -> Unit
    ): TestOutcome {
        val probes = services.testTargets()
        val list = strategies.enabledStrategiesList().toList()
        val total = list.size
        val timeout = prefs.testTimeoutMs.coerceIn(800, 8000)
        Log.d(TAG, "Auto-test started. strategies=$total probes=${probes.size} timeout=$timeout")
        record("autotest_started", mapOf("total" to total.toString(), "count" to probes.size.toString()))

        // System DNS on some TV networks cannot resolve YouTube/googlevideo
        // domains. Resolve probe hosts through DoH once per run so strategies
        // are judged by TLS/HTTP reachability rather than by broken DNS.
        val dns = ProbeDns(DoHClient(socksProxyHost = null))
        val hosts = probes.map { probeHost(it) }
            .filter { it.isNotEmpty() && !ServiceRepository.looksLikeIp(it) }
            .distinct()
        val dnsStarted = SystemClock.elapsedRealtime()
        val dnsResolved = hosts.count { dns.resolve(it).isNotEmpty() }
        val dnsStatus = when {
            hosts.isEmpty() -> "skip"
            dnsResolved == hosts.size -> "ok"
            dnsResolved > 0 -> "partial"
            else -> "failed"
        }
        record("probe_dns", mapOf(
            "phase" to "doh",
            "status" to dnsStatus,
            "total" to hosts.size.toString(),
            "passed" to dnsResolved.toString(),
            "durationMs" to (SystemClock.elapsedRealtime() - dnsStarted).toInt().toString()
        ))
        Log.d(TAG, "Probe DNS resolved $dnsResolved/${hosts.size} hosts via DoH/system")

        var best: StrategyResult? = null
        var bestName: String? = null
        var tested = 0
        var wasCancelled = false
        val port = 10900

        for ((idx, strategy) in list.withIndex()) {
            if (cancelled.get()) {
                wasCancelled = true
                break
            }
            Log.d(TAG, "Testing strategy [${idx + 1}/$total] id=${strategy.id}")
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "запуск прокси", best))
            val result = try {
                testOne(strategy, port, probes, timeout, idx, total, cancelled, best, onProgress, dns)
            } catch (t: Throwable) {
                Log.e(TAG, "Strategy ${strategy.id} threw exception", t)
                record("strategy_exception", mapOf(
                    "strategyId" to strategy.id,
                    "exception" to t.javaClass.simpleName
                ))
                StrategyResult(strategy.id, 0, probes.size, timeout, 0L, System.currentTimeMillis())
            }

            if (cancelled.get() && result == null) {
                wasCancelled = true
                break
            }
            val current = result ?: continue
            tested++
            strategies.recordResult(current)
            onResult(current)
            Log.d(TAG, "Strategy ${strategy.id}: passed=${current.passed}/${current.total} avgMs=${current.avgMs}")
            record("strategy_result", mapOf(
                "strategyId" to strategy.id,
                "passed" to current.passed.toString(),
                "total" to current.total.toString(),
                "avgMs" to current.avgMs.toString()
            ))
            if (current.passed > 0 && (best == null || current.score > best.score)) {
                best = current
                bestName = strategy.name
            }
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "проверено: ${current.passed}/${current.total}", best))
        }

        val outcome = TestOutcome(
            bestId = best?.strategyId,
            bestName = bestName,
            tested = tested,
            cancelled = wasCancelled || cancelled.get(),
            anySuccess = best != null
        )
        record("autotest_finished", mapOf(
            "passed" to (best?.passed ?: 0).toString(),
            "total" to (best?.total ?: probes.size).toString(),
            "strategyId" to (best?.strategyId ?: "none"),
            "status" to if (outcome.cancelled) "cancelled" else if (best != null) "found" else "none"
        ))
        Log.d(TAG, "Auto-test finished. tested=$tested bestId=${best?.strategyId}")
        return outcome
    }

    private fun testOne(
        strategy: Strategy,
        port: Int,
        probes: List<String>,
        timeout: Int,
        idx: Int,
        total: Int,
        cancelled: AtomicBoolean,
        best: StrategyResult?,
        onProgress: (TestProgress) -> Unit,
        dns: ProbeDns
    ): StrategyResult? {
        if (probes.isEmpty() || cancelled.get()) return null
        val session = ProxySession(strategies.resolveArgs(strategy, port), tag = strategy.id)
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .dns(dns.okHttpDns())
            .connectTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout((timeout + 800).toLong(), TimeUnit.MILLISECONDS)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .protocols(listOf(Protocol.HTTP_1_1))
            .retryOnConnectionFailure(false)
            .build()
        try {
            Log.d(TAG, "Starting ByeDPI strategy ${strategy.id} on port $port")
            session.start()
            val ready = session.awaitReady(port, 2600L, cancelled = { cancelled.get() })
            if (cancelled.get()) return null
            if (!ready) {
                record("proxy_not_ready", mapOf("strategyId" to strategy.id))
                return StrategyResult(strategy.id, 0, probes.size, timeout, 0L, System.currentTimeMillis())
            }

            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "проверка всех целей", best))
            val pool = Executors.newFixedThreadPool(minOf(4, probes.size)) { task ->
                Thread(task, "zapret-probe-${strategy.id}").apply { isDaemon = true }
            }
            val results = ArrayList<ProbeResult>(probes.size)
            try {
                val futures = ArrayList<Future<ProbeResult>>(probes.size)
                for ((index, target) in probes.withIndex()) {
                    futures.add(pool.submit(Callable {
                        if (cancelled.get()) {
                            ProbeResult(index + 1, false, timeout, failure = "cancelled")
                        } else {
                            probe(index + 1, target, client, timeout)
                        }
                    }))
                }
                for (future in futures) {
                    if (cancelled.get()) {
                        future.cancel(true)
                        continue
                    }
                    try {
                        results.add(future.get(timeout.toLong() + 1800L, TimeUnit.MILLISECONDS))
                    } catch (t: Throwable) {
                        future.cancel(true)
                        results.add(ProbeResult(
                            results.size + 1, false, timeout,
                            failure = classifyFailure(t)
                        ))
                    }
                }
            } finally {
                pool.shutdownNow()
            }
            if (cancelled.get()) return null

            val passed = results.count { it.passed }
            val latencies = results.filter { it.passed }.map { it.latencyMs }
            val avg = if (latencies.isEmpty()) timeout else latencies.average().toInt()
            val score = passed.toLong() * 100000L - avg
            val result = StrategyResult(
                strategy.id, passed, probes.size, avg, score, System.currentTimeMillis()
            )
            val failures = results.filterNot { it.passed }
                .groupingBy { failureLabel(it) }.eachCount()
                .entries.sortedBy { it.key }
            failures.forEach { (kind, count) ->
                record("probe_failure_group", mapOf(
                    "strategyId" to strategy.id,
                    "phase" to kind,
                    "count" to count.toString()
                ))
            }
            Log.d(TAG, "Strategy ${strategy.id}: ${passed}/${probes.size} successful HTTP probes; failures=$failures")
            return result
        } catch (t: Throwable) {
            Log.e(TAG, "Strategy ${strategy.id} test error", t)
            record("strategy_test_error", mapOf(
                "strategyId" to strategy.id,
                "exception" to t.javaClass.simpleName
            ))
            return StrategyResult(strategy.id, 0, probes.size, timeout, 0L, System.currentTimeMillis())
        } finally {
            session.stopAndJoin()
        }
    }

    private fun probe(index: Int, target: String, client: OkHttpClient, timeoutMs: Int): ProbeResult {
        val urlText = when {
            target.startsWith("http://", true) || target.startsWith("https://", true) -> target
            ServiceRepository.looksLikeIp(target) -> "http://$target/"
            else -> "https://$target/"
        }
        val started = SystemClock.elapsedRealtime()
        return try {
            val request = Request.Builder()
                .url(urlText)
                .header("Accept-Encoding", "identity")
                .header("Accept", "*/*")
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android TV) AppleWebKit/537.36 Chrome/126.0 Safari/537.36"
                )
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val status = response.code
                val elapsed = (SystemClock.elapsedRealtime() - started).toInt().coerceAtLeast(1)
                if (status == 204 || status == 205) {
                    recordProbe(index, true, status, 0L, elapsed, "")
                    ProbeResult(index, true, elapsed, status, 0L)
                } else if (status in 200..299) {
                    val bytes = response.body?.byteStream()?.use { input ->
                        val buffer = ByteArray(4096)
                        input.read(buffer, 0, buffer.size).coerceAtLeast(0).toLong()
                    } ?: 0L
                    val ok = isSuccessfulHttpProbe(status, bytes)
                    recordProbe(index, ok, status, bytes, elapsed, if (ok) "" else "empty_body")
                    ProbeResult(index, ok, elapsed, status, bytes, if (ok) "" else "empty_body")
                } else {
                    recordProbe(index, false, status, 0L, elapsed, "http_${status}")
                    ProbeResult(index, false, elapsed, status, 0L, "http_${status}")
                }
            }
        } catch (t: Throwable) {
            val elapsed = (SystemClock.elapsedRealtime() - started).toInt().coerceAtLeast(1)
            val failure = classifyFailure(t)
            recordProbe(index, false, null, 0L, elapsed, failure)
            ProbeResult(index, false, timeoutMs, failure = failure)
        }
    }

    private fun recordProbe(
        index: Int,
        passed: Boolean,
        status: Int?,
        bytes: Long,
        elapsed: Int,
        failure: String
    ) {
        val fields = linkedMapOf(
            "phase" to if (passed) "http_ok" else failure.ifBlank { "http_failed" },
            "status" to if (passed) "ok" else "failed",
            "passed" to if (passed) "1" else "0",
            "durationMs" to elapsed.toString(),
            "count" to bytes.toString()
        )
        if (status != null) fields["code"] = status.toString()
        record("probe_$index", fields)
    }

    private fun failureLabel(result: ProbeResult): String = when {
        result.httpStatus != null -> "http_${result.httpStatus}"
        result.failure.isNotBlank() -> result.failure
        else -> "unknown"
    }

    private fun classifyFailure(error: Throwable): String {
        val chain = generateSequence(error) { it.cause }.take(8).toList()
        return when {
            chain.any { it is UnknownHostException } -> "dns"
            chain.any { it is SSLException } -> "tls"
            chain.any { it is SocketTimeoutException } -> "connect_timeout"
            chain.any { it is InterruptedIOException } -> "interrupted_io"
            chain.any { it is ConnectException } -> "connection_refused"
            chain.any { it is SocketException } -> "socket_io"
            else -> "io_error"
        }
    }

    private fun record(event: String, fields: Map<String, String>) {
        try {
            DiagnosticStore.record(AppController.appContext, "autotest", event, fields)
        } catch (_: Throwable) {
            // Diagnostics must never break the strategy test.
        }
    }
}

internal fun probeHost(target: String): String {
    val trimmed = target.trim()
    if (trimmed.isEmpty()) return ""
    val noScheme = if (trimmed.contains("://")) trimmed.substringAfter("://") else trimmed
    val authority = noScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    val hostPort = authority.substringAfterLast('@')
    return if (hostPort.startsWith("[")) hostPort.substringBefore("]") else hostPort.substringBefore(':')
}

/**
 * Resolves probe hostnames through DoH first (system DNS on TV networks may be
 * unable to resolve YouTube/googlevideo), falling back to the system resolver.
 */
private class ProbeDns(private val doh: DoHClient) {
    private val cache = ConcurrentHashMap<String, List<InetAddress>>()
    private val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = resolve(hostname)
    }

    @Volatile
    private var dohFailures = 0

    fun okHttpDns(): Dns = dns

    fun resolve(hostname: String): List<InetAddress> {
        val key = hostname.trim().trimEnd('.').lowercase()
        if (key.isEmpty()) return emptyList()
        cache[key]?.let { return it }

        var dohAnswered = false
        var dohAddresses: List<InetAddress> = emptyList()
        if (dohFailures < 2) {
            try {
                val query = DnsWire.buildQuery(key)
                val response = doh.resolve(query)
                if (response != null) {
                    dohFailures = 0
                    dohAnswered = true
                    dohAddresses = DnsWire.parseAddresses(response)
                } else {
                    dohFailures++
                }
            } catch (_: Throwable) {
                dohFailures++
            }
        }

        val result = if (dohAddresses.isNotEmpty()) {
            dohAddresses
        } else {
            val system = try {
                InetAddress.getAllByName(key).toList()
            } catch (_: Throwable) {
                emptyList()
            }
            when {
                system.isNotEmpty() -> system
                dohAnswered -> dohAddresses
                else -> emptyList()
            }
        }
        if (result.isNotEmpty()) cache[key] = result
        return result
    }
}
