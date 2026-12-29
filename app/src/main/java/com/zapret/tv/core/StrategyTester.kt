package com.zapret.tv.core

import android.os.SystemClock
import android.util.Log
import com.zapret.tv.data.Prefs
import com.zapret.tv.data.ServiceProbeSummary
import com.zapret.tv.data.ServiceRepository
import com.zapret.tv.data.ServiceTestTargets
import com.zapret.tv.data.Strategy
import com.zapret.tv.data.StrategyRepository
import com.zapret.tv.data.StrategyResult
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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

internal fun isSuccessfulHttpProbe(statusCode: Int, declaredBytes: Long, downloadedBytes: Long): Boolean {
    if (statusCode !in 200..299) return false
    if (statusCode == 204 || statusCode == 205) return true
    if (declaredBytes == 0L) return false
    val requiredBytes = if (declaredBytes > 0L) minOf(declaredBytes, 256 * 1024L) else 1L
    return downloadedBytes >= requiredBytes
}

/**
 * Runs each enabled service's probe targets through a temporary local ByeDPI
 * SOCKS5 proxy. A failed first target never suppresses checks of the remaining targets.
 */
class StrategyTester(
    private val prefs: Prefs,
    private val strategies: StrategyRepository,
    private val services: ServiceRepository
) {
    private val TAG = "ZapretTV-Tester"
    private val sslFactory = SSLContext.getInstance("TLS").apply { init(null, null, null) }.socketFactory

    private data class Target(val serviceId: String, val url: String)
    private data class ProbeAttempt(val target: Target, val passed: Boolean, val latencyMs: Int)

    fun run(
        cancelled: AtomicBoolean,
        onProgress: (TestProgress) -> Unit,
        onResult: (StrategyResult) -> Unit
    ): TestOutcome {
        val groups = services.testTargetGroups()
        val targets = groups.flatMap { group -> group.targets.map { Target(group.serviceId, it) } }
        val list = strategies.enabledStrategiesList().toList()
        val total = list.size
        Log.d(TAG, "Auto-test started. strategies=" + total + " probes=" + targets.size +
            " services=" + groups.map { it.serviceId } + " timeout=" + prefs.testTimeoutMs)
        val timeout = prefs.testTimeoutMs.coerceIn(800, 8000)
        DiagnosticsLogger.event(
            "autotest.plan",
            "strategies=" + total + ";targets=" + targets.size + ";services=" + groups.size + ";timeoutMs=" + timeout
        )
        var best: StrategyResult? = null
        var bestName: String? = null
        var tested = 0
        val port = 10900
        var wasCancelled = false

        for ((idx, strategy) in list.withIndex()) {
            if (cancelled.get()) {
                wasCancelled = true
                break
            }
            Log.d(TAG, "Testing strategy [" + (idx + 1) + "/" + total + "] id=" + strategy.id)
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "запуск прокси", best))
            val result = try {
                testOne(strategy, port, groups, targets, timeout, idx, total, cancelled, best, onProgress)
            } catch (t: Throwable) {
                Log.e(TAG, "Strategy " + strategy.id + " threw exception", t)
                emptyResult(strategy.id, groups, targets.size, timeout)
            }
            if (cancelled.get() && result == null) {
                wasCancelled = true
                break
            }
            val r = result ?: continue
            tested++
            DiagnosticsLogger.event(
                "autotest.strategy.result",
                "id=" + r.strategyId + ";passed=" + r.passed + ";total=" + r.total + ";avgMs=" + r.avgMs
            )
            strategies.recordResult(r)
            onResult(r)
            Log.d(TAG, "Strategy " + strategy.id + " result: passed=" + r.passed + "/" + r.total +
                " avgMs=" + r.avgMs + " score=" + r.score)
            if (r.passed > 0 && (best == null || r.score > best.score)) {
                best = r
                bestName = strategy.name
            }
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, servicePhase(r), best))
        }

        Log.d(TAG, "Auto-test finished. tested=" + tested + " bestId=" + best?.strategyId + " bestName=" + bestName)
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
        groups: List<ServiceTestTargets>,
        targets: List<Target>,
        timeout: Int,
        idx: Int,
        total: Int,
        cancelled: AtomicBoolean,
        best: StrategyResult?,
        onProgress: (TestProgress) -> Unit
    ): StrategyResult? {
        if (targets.isEmpty() || cancelled.get()) return null
        val session = ProxySession(strategies.resolveArgs(strategy, port), tag = strategy.id)
        try {
            Log.d(TAG, "Starting strategy " + strategy.id + " on proxy port " + port)
            session.start()
            val ready = session.awaitReady(port, 2600, cancelled = { cancelled.get() })
            if (cancelled.get()) return null
            if (!ready) {
                Log.d(TAG, "Proxy not ready for strategy " + strategy.id)
                return emptyResult(strategy.id, groups, targets.size, timeout)
            }

            Log.d(TAG, "Proxy ready; probing all " + targets.size + " targets concurrently")
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "проверка всех целей", best))
            val attempts = probeAll(targets, port, timeout, cancelled)
            if (cancelled.get()) return null

            val serviceResults = LinkedHashMap<String, ServiceProbeSummary>()
            for (group in groups) {
                val groupAttempts = attempts.filter { it.target.serviceId == group.serviceId }
                val passed = groupAttempts.count { it.passed }
                val latencies = groupAttempts.filter { it.passed }.map { it.latencyMs }
                val avgMs = if (latencies.isEmpty()) timeout else latencies.average().toInt()
                val quality = if (group.targets.isEmpty()) 0.0 else passed.toDouble() / group.targets.size
                serviceResults[group.serviceId] = ServiceProbeSummary(
                    serviceName = group.serviceName,
                    passed = passed,
                    total = group.targets.size,
                    avgMs = avgMs,
                    score = (quality * 1_000_000.0).toLong() - avgMs
                )
            }

            val passed = attempts.count { it.passed }
            val successfulLatencies = attempts.filter { it.passed }.map { it.latencyMs }
            val avg = if (successfulLatencies.isEmpty()) timeout else successfulLatencies.average().toInt()
            val totalWeight = groups.sumOf { it.priority.coerceAtLeast(1) }.coerceAtLeast(1)
            val weightedQuality = groups.sumOf { group ->
                val summary = serviceResults[group.serviceId]
                val quality = if (summary == null || summary.total == 0) 0.0 else summary.passed.toDouble() / summary.total
                group.priority.coerceAtLeast(1) * quality
            }
            val score = ((weightedQuality / totalWeight) * 1_000_000.0).toLong() - avg
            val result = StrategyResult(
                strategyId = strategy.id,
                passed = passed,
                total = targets.size,
                avgMs = avg,
                score = score,
                updatedAt = System.currentTimeMillis(),
                serviceResults = serviceResults
            )
            Log.d(TAG, "Final strategy " + strategy.id + ": " + passed + "/" + targets.size +
                " avgMs=" + avg + " score=" + score)
            return result
        } catch (t: Throwable) {
            Log.e(TAG, "Exception during strategy " + strategy.id, t)
            return emptyResult(strategy.id, groups, targets.size, timeout)
        } finally {
            session.stopAndJoin()
        }
    }

    private fun emptyResult(
        strategyId: String,
        groups: List<ServiceTestTargets>,
        total: Int,
        timeout: Int
    ): StrategyResult {
        val byService = groups.associate { group ->
            group.serviceId to ServiceProbeSummary(
                serviceName = group.serviceName,
                passed = 0,
                total = group.targets.size,
                avgMs = timeout,
                score = -timeout.toLong()
            )
        }
        return StrategyResult(
            strategyId = strategyId,
            passed = 0,
            total = total,
            avgMs = timeout,
            score = 0L,
            updatedAt = System.currentTimeMillis(),
            serviceResults = byService
        )
    }

    private fun servicePhase(result: StrategyResult): String =
        result.serviceResults.values.joinToString(" · ") {
            it.serviceName + " " + it.passed + "/" + it.total
        }.ifBlank { "проверено: " + result.passed + "/" + result.total }

    private fun probeAll(
        targets: List<Target>,
        port: Int,
        timeoutMs: Int,
        cancelled: AtomicBoolean
    ): List<ProbeAttempt> {
        if (targets.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(minOf(targets.size, 12)) { r ->
            Thread(r, "zapret-probe").apply { isDaemon = true }
        }
        try {
            val futures = targets.map { target ->
                target to pool.submit(Callable {
                    if (cancelled.get()) ProbeAttempt(target, false, timeoutMs)
                    else {
                        val outcome = probe(target.url, port, timeoutMs)
                        ProbeAttempt(target, outcome.first, outcome.second)
                    }
                })
            }
            val results = ArrayList<ProbeAttempt>(targets.size)
            val deadline = SystemClock.elapsedRealtime() + timeoutMs.toLong() + 1500L
            for ((target, future) in futures) {
                if (cancelled.get()) {
                    future.cancel(true)
                    continue
                }
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0L) {
                    future.cancel(true)
                    results.add(ProbeAttempt(target, false, timeoutMs))
                    continue
                }
                try {
                    results.add(future.get(remaining, TimeUnit.MILLISECONDS))
                } catch (_: Exception) {
                    future.cancel(true)
                    results.add(ProbeAttempt(target, false, timeoutMs))
                }
            }
            return results
        } finally {
            pool.shutdownNow()
        }
    }

    private fun probe(target: String, port: Int, timeoutMs: Int): Pair<Boolean, Int> {
        val urlStr = when {
            target.startsWith("http://") || target.startsWith("https://") -> target
            ServiceRepository.looksLikeIp(target) -> "http://" + target + "/"
            else -> "https://" + target + "/"
        }
        val start = SystemClock.elapsedRealtime()
        var conn: HttpURLConnection? = null
        try {
            val url = URL(urlStr)
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
            conn = url.openConnection(proxy) as HttpURLConnection
            if (conn is HttpsURLConnection) conn.sslSocketFactory = sslFactory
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
            if (code !in 200..299) {
                val ms = (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
                Log.d(TAG, "Probe HTTP " + code + " for " + urlStr + " (not success) latency=" + ms)
                return false to ms
            }

            val declared = conn.contentLengthLong
            var actual = 0L
            val limit = when {
                declared > 0L -> minOf(declared, 256 * 1024L)
                declared < 0L -> 64 * 1024L
                else -> 0L
            }
            if (limit > 0L) {
                conn.inputStream.use { stream ->
                    val buf = ByteArray(8192)
                    while (actual < limit) {
                        val n = stream.read(buf, 0, minOf(buf.size.toLong(), limit - actual).toInt())
                        if (n < 0) break
                        actual += n
                    }
                }
            }
            val ok = isSuccessfulHttpProbe(code, declared, actual)
            val ms = (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
            Log.d(TAG, "Probe HTTP " + code + " ok=" + ok + " bytes=" + actual + " declared=" + declared + " latency=" + ms)
            return ok to ms
        } catch (_: Throwable) {
            val ms = (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
            Log.d(TAG, "Probe failed for " + urlStr + " after " + ms + "ms")
            return false to timeoutMs
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }
}
