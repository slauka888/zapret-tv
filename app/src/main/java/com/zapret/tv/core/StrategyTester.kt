package com.zapret.tv.core

import android.os.SystemClock
import android.util.Log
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
    private val TAG = "ZapretTV-Tester"
    private val sslFactory = SSLContext.getInstance("TLS").apply { init(null, null, null) }.socketFactory

    fun run(
        cancelled: AtomicBoolean,
        onProgress: (TestProgress) -> Unit,
        onResult: (StrategyResult) -> Unit
    ): TestOutcome {
        val probes = services.testTargets()
        val list = strategies.enabledStrategiesList().toList()
        val total = list.size
        Log.d(TAG, "Auto-test started. total strategies=$total probes=${probes.size} timeout=${prefs.testTimeoutMs}")
        val timeout = prefs.testTimeoutMs.coerceIn(800, 8000)
        var best: StrategyResult? = null
        var bestName: String? = null
        var tested = 0
        val port = 10900
        var wasCancelled = false

        for ((idx, strategy) in list.withIndex()) {
            if (cancelled.get()) { wasCancelled = true; break }
            Log.d(TAG, "Testing strategy [${idx + 1}/$total] id=${strategy.id} name='${strategy.name}' args='${strategy.args}'")
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "запуск прокси", best))
            val result = try {
                testOne(strategy, port, probes, timeout, idx, total, cancelled, best, onProgress)
            } catch (t: Throwable) {
                Log.e(TAG, "Strategy ${strategy.id} threw exception", t)
                StrategyResult(strategy.id, 0, probes.size, timeout, 0L, System.currentTimeMillis())
            }
            if (cancelled.get() && result == null) { wasCancelled = true; break }
            val r = result ?: continue
            tested++
            strategies.recordResult(r)
            onResult(r)
            Log.d(TAG, "Strategy ${strategy.id} result: passed=${r.passed}/${r.total} avgMs=${r.avgMs} score=${r.score}")
            if (r.passed > 0 && (best == null || r.score > best.score)) {
                best = r
                bestName = strategy.name
            }
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "проверено: ${r.passed}/${r.total}", best))
        }
        Log.d(TAG, "Auto-test finished. tested=$tested bestId=${best?.strategyId} bestName=$bestName")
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
            Log.d(TAG, "  ${strategy.id}: starting ByeDPI proxy on port $port with args='${strategy.args}'")
            session.start()
            val ready = session.awaitReady(port, 2600, cancelled = { cancelled.get() })
            if (cancelled.get()) return null
            if (!ready) {
                Log.d(TAG, "  ${strategy.id}: proxy NOT ready within 2600ms")
                return StrategyResult(strategy.id, 0, probes.size, timeout, 0L, System.currentTimeMillis())
            }
            Log.d(TAG, "  ${strategy.id}: proxy ready, probing targets...")
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "проверка целей", best))
            val primary = probe(probes[0], port, timeout)
            Log.d(TAG, "  ${strategy.id}: primary target ${probes[0]} result=${primary.first} latency=${primary.second}ms")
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
                    var extraIdx = 0
                    for (f in futures) {
                        try {
                            val res = f.get(timeout.toLong() + 1200L, TimeUnit.MILLISECONDS)
                            if (res.first) {
                                passed++
                                passedLatencies.add(res.second)
                                Log.d(TAG, "  ${strategy.id}: extra target ${extras[extraIdx]} result=${res.first} latency=${res.second}ms")
                            }
                        } catch (_: Exception) {
                            f.cancel(true)
                        }
                        extraIdx++
                    }
                } finally {
                    pool.shutdownNow()
                }
            }
            if (cancelled.get()) return null
            val avg = if (passedLatencies.isEmpty()) timeout else passedLatencies.average().toInt()
            val score = passed.toLong() * 100000L - avg
            Log.d(TAG, "  ${strategy.id}: FINAL passed=$passed/${probes.size} avgMs=$avg score=$score")
            return StrategyResult(strategy.id, passed, probes.size, avg, score, System.currentTimeMillis())
        } catch (t: Throwable) {
            Log.e(TAG, "  ${strategy.id}: exception during test", t)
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
            Log.d(TAG, "    Probe: connecting to $urlStr via SOCKS5 127.0.0.1:$port")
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
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            if (stream != null) {
                val buf = ByteArray(8192)
                val cap = 256 * 1024L
                val limit = if (declared > 0) minOf(declared, cap) else 64 * 1024L
                while (actual < limit) {
                    val n = stream.read(buf, 0, minOf(buf.size.toLong(), limit - actual).toInt())
                    if (n < 0) break
                    actual += n
                }
                try { stream.close() } catch (_: Exception) {}
            }
            val ok = code in 200..599 && (declared <= 0 || actual >= minOf(declared, 256 * 1024L))
            val ms = (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
            Log.d(TAG, "    Probe: $urlStr HTTP $code ok=$ok latency=$ms ms")
            return Pair(ok, ms)
        } catch (_: Throwable) {
            val ms = (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
            Log.d(TAG, "    Probe: $urlStr FAILED after $ms ms")
            return Pair(false, timeoutMs)
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }
}
