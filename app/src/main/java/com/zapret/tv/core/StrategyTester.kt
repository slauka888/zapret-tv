package com.zapret.tv.core

import android.os.SystemClock
import com.zapret.tv.data.Prefs
import com.zapret.tv.data.ServiceRepository
import com.zapret.tv.data.Strategy
import com.zapret.tv.data.StrategyRepository
import com.zapret.tv.data.StrategyResult
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext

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

/**
 * Runs every strategy through a temporary local ByeDPI proxy and checks
 * reachability of the selected service targets via SOCKS5 HTTPS.
 */
class StrategyTester(
    private val prefs: Prefs,
    private val strategies: StrategyRepository,
    private val services: ServiceRepository
) {
    companion object {
        private const val MAX_PROBE_BYTES = 64 * 1024L
        private const val MIN_UNKNOWN_LENGTH_BYTES = 1024L

        /** A reachability probe passes only on a successful HTTP status and a real response body. */
        internal fun isProbeSuccessful(code: Int, actualBytes: Long, declaredBytes: Long): Boolean {
            if (code !in 200..299) return false
            if (code == 204) return true
            if (declaredBytes == 0L) return false
            val requiredBytes = if (declaredBytes > 0L) {
                minOf(declaredBytes, MAX_PROBE_BYTES)
            } else {
                MIN_UNKNOWN_LENGTH_BYTES
            }
            return actualBytes >= requiredBytes
        }
    }

    private val sslFactory = SSLContext.getInstance("TLS").apply { init(null, null, null) }.socketFactory

    fun run(
        cancelled: AtomicBoolean,
        onProgress: (TestProgress) -> Unit,
        onResult: (StrategyResult) -> Unit
    ): TestOutcome {
        val probes = services.testTargets()
        val list = strategies.strategies.toList()
        val total = list.size
        val timeout = prefs.testTimeoutMs.coerceIn(800, 8000)
        DiagnosticsLogger.event(
            "autotest.run.start",
            "strategies=$total;targets=${probes.size};timeoutMs=$timeout"
        )
        var best: StrategyResult? = null
        var bestName: String? = null
        var tested = 0
        val port = 10900
        var wasCancelled = false

        for ((idx, strategy) in list.withIndex()) {
            if (cancelled.get()) { wasCancelled = true; break }
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "запуск прокси", best))
            val result = try {
                testOne(strategy, port, probes, timeout, idx, total, cancelled, best, onProgress)
            } catch (t: Throwable) {
                StrategyResult(strategy.id, 0, probes.size, timeout, 0L, System.currentTimeMillis())
            }
            if (cancelled.get() && result == null) { wasCancelled = true; break }
            val r = result ?: continue
            tested++
            strategies.recordResult(r)
            DiagnosticsLogger.event(
                "autotest.strategy.result",
                "index=${idx + 1};passed=${r.passed};total=${r.total};latencyMs=${r.avgMs}"
            )
            onResult(r)
            if (r.passed > 0 && (best == null || r.score > best.score)) {
                best = r
                bestName = strategy.name
            }
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "проверено: ${r.passed}/${r.total}", best))
        }
        DiagnosticsLogger.event(
            "autotest.run.finish",
            "tested=$tested;bestFound=${best != null};cancelled=${wasCancelled || cancelled.get()}"
        )
        return TestOutcome(
            bestId = best?.strategyId,
            bestName = bestName,
            tested = tested,
            cancelled = wasCancelled || cancelled.get(),
            anySuccess = best != null
        )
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
        onProgress: (TestProgress) -> Unit
    ): StrategyResult? {
        if (probes.isEmpty() || cancelled.get()) return null
        val session = ProxySession(strategies.resolveArgs(strategy, port), tag = strategy.id)
        try {
            session.start()
            val ready = session.awaitReady(port, 2600, cancelled = { cancelled.get() })
            if (cancelled.get()) return null
            if (!ready) {
                return StrategyResult(strategy.id, 0, probes.size, timeout, 0L, System.currentTimeMillis())
            }
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "проверка целей", best))
            val primary = probe(probes[0], port, timeout)
            if (!primary.first) {
                return StrategyResult(strategy.id, 0, probes.size, timeout, 0L, System.currentTimeMillis())
            }
            val passedLatencies = ArrayList<Int>()
            passedLatencies.add(primary.second)
            var passed = 1
            val extras = probes.drop(1)
            if (extras.isNotEmpty()) {
                val pool = Executors.newFixedThreadPool(minOf(4, extras.size)) { r ->
                    Thread(r, "zapret-probe-${strategy.id}").apply { isDaemon = true }
                }
                try {
                    val futures = ArrayList<Future<Pair<Boolean, Int>>>()
                    for (extra in extras) {
                        futures.add(pool.submit(Callable {
                            if (cancelled.get()) Pair(false, timeout) else probe(extra, port, timeout)
                        }))
                    }
                    for (f in futures) {
                        try {
                            val res = f.get(timeout.toLong() + 1200L, TimeUnit.MILLISECONDS)
                            if (res.first) {
                                passed++
                                passedLatencies.add(res.second)
                            }
                        } catch (_: Exception) {
                            f.cancel(true)
                        }
                    }
                } finally {
                    pool.shutdownNow()
                }
            }
            if (cancelled.get()) return null
            val avg = if (passedLatencies.isEmpty()) timeout else passedLatencies.average().toInt()
            val score = passed.toLong() * 100000L - avg
            return StrategyResult(strategy.id, passed, probes.size, avg, score, System.currentTimeMillis())
        } catch (t: Throwable) {
            return StrategyResult(strategy.id, 0, probes.size, timeout, 0L, System.currentTimeMillis())
        } finally {
            session.stopAndJoin()
        }
    }

    private fun probe(target: String, port: Int, timeoutMs: Int): Pair<Boolean, Int> {
        val urlStr = when {
            target.startsWith("http://") || target.startsWith("https://") -> target
            ServiceRepository.looksLikeIp(target) -> "http://$target/"
            else -> "https://$target/"
        }
        val start = SystemClock.elapsedRealtime()
        var conn: HttpURLConnection? = null
        try {
            val url = URL(urlStr)
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
            conn = url.openConnection(proxy) as HttpURLConnection
            if (conn is HttpsURLConnection) {
                conn.sslSocketFactory = sslFactory
            }
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.setRequestProperty("Connection", "close")
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"
            )
            val code = conn.responseCode
            val declared = conn.contentLengthLong
            var actual = 0L
            if (code in 200..299 && code != 204) {
                val buf = ByteArray(8192)
                conn.inputStream?.use { stream ->
                    while (actual < MAX_PROBE_BYTES) {
                        val remaining = MAX_PROBE_BYTES - actual
                        val n = stream.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        if (n < 0) break
                        actual += n
                    }
                }
            }
            val ok = isProbeSuccessful(code, actual, declared)
            val ms = (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
            DiagnosticsLogger.event(
                "probe.http",
                "status=$code;bytes=$actual;declared=$declared;passed=$ok;elapsedMs=$ms"
            )
            return Pair(ok, ms)
        } catch (t: Throwable) {
            DiagnosticsLogger.event("probe.error", "type=${t.javaClass.simpleName}")
            return Pair(false, timeoutMs)
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }
}
