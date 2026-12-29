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
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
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
    val anySuccess: Boolean,
    val diagnosticSummary: String = ""
)

/** Classifies network failures without retaining exception messages or host names. */
internal fun classifyProbeFailure(error: Throwable, phase: String): String {
    val chain = generateSequence(error) { it.cause }.take(8).toList()
    return when {
        chain.any { it is UnknownHostException } -> "dns"
        chain.any { it is SSLException } -> "tls"
        chain.any { it is SocketTimeoutException } -> if (phase == "read") "read_timeout" else "connect_timeout"
        chain.any { it is InterruptedIOException } -> if (phase == "read") "read_timeout" else "connect_timeout"
        chain.any { it is NoRouteToHostException } -> "no_route"
        chain.any { it is ConnectException } -> "connection_refused"
        chain.any { it is SocketException } -> "socket_io"
        else -> "io_error"
    }
}

/** Any parsed HTTP status proves DNS/TCP/TLS and an HTTP response completed. */
internal fun isHttpResponseReachable(statusCode: Int?): Boolean =
    statusCode != null && statusCode in 100..599

/** A googlevideo root request diagnoses CDN transport, not playable video content. */
internal fun isYoutubeCdnDiagnosticTarget(target: String): Boolean {
    val normalized = target.trim().substringAfter("://", target.trim())
    val host = normalized.substringBefore('/').substringBefore(':').trimEnd('.').lowercase()
    return host == "googlevideo.com" || host.endsWith(".googlevideo.com")
}

internal fun isSuccessfulHttpProbe(statusCode: Int, declaredBytes: Long, downloadedBytes: Long): Boolean {
    if (statusCode !in 200..299) return false
    if (statusCode == 204 || statusCode == 205) return true
    if (declaredBytes == 0L) return false
    val requiredBytes = if (declaredBytes > 0L) minOf(declaredBytes, 256 * 1024L) else 1L
    return downloadedBytes >= requiredBytes
}

internal fun qualifiesForStrategySelection(result: StrategyResult, requireYoutube: Boolean): Boolean {
    if (!requireYoutube) return result.passed > 0
    return (result.serviceResults["youtube"]?.passed ?: 0) > 0
}

internal fun formatYoutubeCdnSummary(
    probeCount: Int,
    httpResponses: Int,
    statusCounts: Map<Int, Int>
): String {
    if (probeCount <= 0) return ""
    val safeResponses = httpResponses.coerceIn(0, probeCount)
    val withoutResponse = probeCount - safeResponses
    val codes = statusCounts.toSortedMap().entries.joinToString(", ") {
        it.key.toString() + "×" + it.value
    }
    return "YouTube CDN: HTTP $safeResponses/$probeCount, без HTTP-ответа $withoutResponse" +
        if (codes.isNotBlank()) "; коды: $codes" else ""
}

internal fun formatProbeTargetOutcome(
    index: Int,
    passed: Boolean,
    httpStatus: Int?,
    failureKind: String,
    outcome: String,
    diagnosticOnly: Boolean = false
): String {
    val result = when {
        passed -> "ok"
        httpStatus != null -> "http_$httpStatus"
        failureKind.isNotBlank() -> failureKind
        else -> outcome.ifBlank { "failed" }
    }
    return "$index:" + (if (diagnosticOnly) "cdn_" else "") + result
}

internal fun probeTargetScheme(target: String): String = when {
    target.startsWith("http://", ignoreCase = true) -> "http"
    target.startsWith("https://", ignoreCase = true) -> "https"
    ServiceRepository.looksLikeIp(target) -> "http"
    else -> "https"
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

    private data class Target(val serviceId: String, val targetIndex: Int, val url: String)
    private data class ProbeDetails(
        val passed: Boolean,
        val latencyMs: Int,
        val outcome: String,
        val httpStatus: Int? = null,
        val bytesRead: Long = 0L,
        val contentLength: Long = -1L,
        val failureKind: String = "",
        val exceptionType: String = ""
    )
    private data class ProbeAttempt(val target: Target, val details: ProbeDetails)

    fun run(
        cancelled: AtomicBoolean,
        onProgress: (TestProgress) -> Unit,
        onResult: (StrategyResult) -> Unit
    ): TestOutcome {
        val groups = services.testTargetGroups()
        val targets = groups.flatMap { group ->
            group.targets.mapIndexed { index, url -> Target(group.serviceId, index + 1, url) }
        }
        val list = strategies.enabledStrategiesList().toList()
        val total = list.size
        val requireYoutube = groups.any { it.serviceId == "youtube" }
        Log.d(TAG, "Auto-test started. strategies=" + total + " probes=" + targets.size +
            " services=" + groups.map { it.serviceId } + " timeout=" + prefs.testTimeoutMs)
        val timeout = prefs.testTimeoutMs.coerceIn(800, 8000)
        DiagnosticsLogger.event(
            "autotest.plan",
            "strategies=" + total +
                ";targets=" + targets.size +
                ";services=" + groups.joinToString(",") { it.serviceId + ":" + it.targets.size } +
                ";timeoutMs=" + timeout
        )
        var best: StrategyResult? = null
        var bestName: String? = null
        var tested = 0
        var cdnProbeCount = 0
        var cdnHttpResponses = 0
        val cdnHttpStatusCounts = LinkedHashMap<Int, Int>()
        val port = 10900
        var wasCancelled = false

        for ((idx, strategy) in list.withIndex()) {
            if (cancelled.get()) {
                wasCancelled = true
                break
            }
            Log.d(TAG, "Testing strategy [" + (idx + 1) + "/" + total + "] id=" + strategy.id)
            DiagnosticsLogger.event(
                "autotest.strategy.started",
                "index=" + (idx + 1) + ";total=" + total + ";id=" + strategy.id
            )
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "запуск прокси", best))
            val result = try {
                testOne(strategy, port, groups, targets, timeout, idx, total, cancelled, best, onProgress)
            } catch (t: Throwable) {
                Log.e(TAG, "Strategy " + strategy.id + " threw exception", t)
                DiagnosticsLogger.event(
                    "autotest.strategy.exception",
                    "id=" + strategy.id + ";kind=" + classifyProbeFailure(t, "connect") +
                        ";exception=" + t.javaClass.simpleName
                )
                emptyResult(strategy.id, groups, timeout)
            }
            if (cancelled.get() && result == null) {
                wasCancelled = true
                break
            }
            val r = result ?: continue
            tested++
            cdnProbeCount += r.diagnosticProbeCount
            cdnHttpResponses += r.diagnosticHttpResponses
            for ((status, count) in r.diagnosticHttpStatusCounts) {
                cdnHttpStatusCounts[status] = (cdnHttpStatusCounts[status] ?: 0) + count
            }
            DiagnosticsLogger.event(
                "autotest.strategy.result",
                "id=" + r.strategyId + ";passed=" + r.passed + ";total=" + r.total +
                    ";avgMs=" + r.avgMs + ";score=" + r.score
            )
            for ((serviceId, summary) in r.serviceResults) {
                DiagnosticsLogger.event(
                    "autotest.service.result",
                    "strategy=" + r.strategyId + ";service=" + serviceId +
                        ";passed=" + summary.passed + ";total=" + summary.total +
                        ";avgMs=" + summary.avgMs + ";score=" + summary.score
                )
            }
            strategies.recordResult(r)
            onResult(r)
            Log.d(TAG, "Strategy " + strategy.id + " result: passed=" + r.passed + "/" + r.total +
                " avgMs=" + r.avgMs + " score=" + r.score)
            if (qualifiesForStrategySelection(r, requireYoutube) && (best == null || r.score > best.score)) {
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
            anySuccess = best != null,
            diagnosticSummary = formatYoutubeCdnSummary(
                cdnProbeCount, cdnHttpResponses, cdnHttpStatusCounts
            )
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
            val proxyStartAt = SystemClock.elapsedRealtime()
            session.start()
            val ready = session.awaitReady(port, 2600, cancelled = { cancelled.get() })
            DiagnosticsLogger.event(
                "autotest.proxy.ready",
                "strategy=" + strategy.id + ";ready=" + ready +
                    ";waitMs=" + (SystemClock.elapsedRealtime() - proxyStartAt) +
                    ";nativeAlive=" + session.isProxyAlive() +
                    ";exitCode=" + (session.exitCode ?: -999)
            )
            if (cancelled.get()) return null
            if (!ready) {
                Log.d(TAG, "Proxy not ready for strategy " + strategy.id)
                return emptyResult(strategy.id, groups, timeout)
            }

            Log.d(TAG, "Proxy ready; probing all " + targets.size + " targets concurrently")
            onProgress(TestProgress(idx + 1, total, strategy.id, strategy.name, "проверка всех целей", best))
            val attempts = probeAll(targets, port, timeout, cancelled)
            if (cancelled.get()) return null
            val cdnAttempts = attempts.filter { isYoutubeCdnDiagnosticTarget(it.target.url) }
            val cdnHttpStatusCounts = cdnAttempts.mapNotNull { it.details.httpStatus }
                .groupingBy { it }.eachCount()

            // Aggregate probes by service and failure category. This preserves the
            // useful failure signal without writing one event for every target.
            for (group in groups) {
                val groupAttempts = attempts.filter { it.target.serviceId == group.serviceId }
                if (groupAttempts.isEmpty()) continue
                val diagnosticAttempts = groupAttempts.filter {
                    isYoutubeCdnDiagnosticTarget(it.target.url)
                }
                val scoredAttempts = groupAttempts.filterNot {
                    isYoutubeCdnDiagnosticTarget(it.target.url)
                }
                val failures = groupAttempts.filterNot { it.details.passed }
                val failureCounts = failures.groupingBy { attempt ->
                    val p = attempt.details
                    val kind = if (p.httpStatus != null) "http_" + p.httpStatus
                        else p.failureKind.ifBlank { p.outcome }
                    if (isYoutubeCdnDiagnosticTarget(attempt.target.url)) "cdn_" + kind else kind
                }.eachCount().entries.sortedBy { it.key }
                    .joinToString(",") { it.key + ":" + it.value }
                    .ifBlank { "none" }
                val schemes = groupAttempts.groupingBy { probeTargetScheme(it.target.url) }
                    .eachCount().entries.sortedBy { it.key }
                    .joinToString(",") { it.key + ":" + it.value }
                val failedTargets = failures.take(4).joinToString(",") { it.target.targetIndex.toString() }
                    .ifBlank { "none" }
                // Keep diagnostics useful without exporting hostnames, IPs, or URLs.
                // Target indices are stable within each service group and identify the
                // exact probe (including YouTube generate_204 at index 1).
                val targetOutcomes = groupAttempts.joinToString(",") { attempt ->
                    formatProbeTargetOutcome(
                        index = attempt.target.targetIndex,
                        passed = attempt.details.passed,
                        httpStatus = attempt.details.httpStatus,
                        failureKind = attempt.details.failureKind,
                        outcome = attempt.details.outcome,
                        diagnosticOnly = isYoutubeCdnDiagnosticTarget(attempt.target.url)
                    )
                }.ifBlank { "none" }
                val protocolCounts = groupAttempts.groupingBy { probeTargetScheme(it.target.url) }
                    .eachCount().entries.sortedBy { it.key }
                    .joinToString(",") { it.key + ":" + it.value }
                    .ifBlank { "none" }
                val avgMs = groupAttempts.map { it.details.latencyMs }.average().toInt()
                val maxMs = groupAttempts.maxOfOrNull { it.details.latencyMs } ?: 0
                DiagnosticsLogger.event(
                    "autotest.probe.summary",
                    "strategy=" + strategy.id +
                        ";service=" + group.serviceId +
                        ";passed=" + scoredAttempts.count { it.details.passed } +
                        ";total=" + scoredAttempts.size +
                        ";probeCount=" + groupAttempts.size +
                        ";diagnosticOnly=" + (groupAttempts.size - scoredAttempts.size) +
                        ";httpResponses=" + groupAttempts.count { isHttpResponseReachable(it.details.httpStatus) } +
                        ";transportFailures=" + groupAttempts.count { !isHttpResponseReachable(it.details.httpStatus) } +
                        ";cdnHttpResponses=" + diagnosticAttempts.count { isHttpResponseReachable(it.details.httpStatus) } +
                        ";cdnTransportFailures=" + diagnosticAttempts.count { !isHttpResponseReachable(it.details.httpStatus) } +
                        ";failures=" + failureCounts +
                        ";failedTargetsSample=" + failedTargets +
                        ";targetOutcomes=" + targetOutcomes +
                        ";schemes=" + protocolCounts +
                        ";avgMs=" + avgMs +
                        ";maxMs=" + maxMs
                )
            }

            val serviceResults = LinkedHashMap<String, ServiceProbeSummary>()
            for (group in groups) {
                val groupAttempts = attempts.filter { it.target.serviceId == group.serviceId }
                val scoredAttempts = groupAttempts.filterNot {
                    isYoutubeCdnDiagnosticTarget(it.target.url)
                }
                val passed = scoredAttempts.count { it.details.passed }
                val latencies = scoredAttempts.filter { it.details.passed }.map { it.details.latencyMs }
                val avgMs = if (latencies.isEmpty()) timeout else latencies.average().toInt()
                val quality = if (scoredAttempts.isEmpty()) 0.0 else passed.toDouble() / scoredAttempts.size
                serviceResults[group.serviceId] = ServiceProbeSummary(
                    serviceName = group.serviceName,
                    passed = passed,
                    total = scoredAttempts.size,
                    avgMs = avgMs,
                    score = (quality * 1_000_000.0).toLong() - avgMs
                )
            }

            val scoredAttempts = attempts.filterNot {
                isYoutubeCdnDiagnosticTarget(it.target.url)
            }
            val passed = scoredAttempts.count { it.details.passed }
            val successfulLatencies = scoredAttempts.filter { it.details.passed }.map { it.details.latencyMs }
            val avg = if (successfulLatencies.isEmpty()) timeout else successfulLatencies.average().toInt()
            val scoredTotal = scoredAttempts.size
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
                total = scoredTotal,
                avgMs = avg,
                score = score,
                updatedAt = System.currentTimeMillis(),
                serviceResults = serviceResults,
                diagnosticProbeCount = cdnAttempts.size,
                diagnosticHttpResponses = cdnAttempts.count {
                    isHttpResponseReachable(it.details.httpStatus)
                },
                diagnosticHttpStatusCounts = cdnHttpStatusCounts
            )
            Log.d(TAG, "Final strategy " + strategy.id + ": " + passed + "/" + scoredTotal +
                " scored probes (network probes=" + targets.size + ") avgMs=" + avg + " score=" + score)
            return result
        } catch (t: Throwable) {
            Log.e(TAG, "Exception during strategy " + strategy.id, t)
            DiagnosticsLogger.event(
                "autotest.strategy.exception",
                "id=" + strategy.id + ";kind=" + classifyProbeFailure(t, "connect") +
                    ";exception=" + t.javaClass.simpleName
            )
            return emptyResult(strategy.id, groups, timeout)
        } finally {
            session.stopAndJoin()
        }
    }

    private fun emptyResult(
        strategyId: String,
        groups: List<ServiceTestTargets>,
        timeout: Int
    ): StrategyResult {
        val byService = groups.associate { group ->
            val scoredTotal = group.targets.count { !isYoutubeCdnDiagnosticTarget(it) }
            group.serviceId to ServiceProbeSummary(
                serviceName = group.serviceName,
                passed = 0,
                total = scoredTotal,
                avgMs = timeout,
                score = -timeout.toLong()
            )
        }
        val scoredTotal = groups.sumOf { group ->
            group.targets.count { !isYoutubeCdnDiagnosticTarget(it) }
        }
        return StrategyResult(
            strategyId = strategyId,
            passed = 0,
            total = scoredTotal,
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
                    if (cancelled.get()) {
                        ProbeAttempt(target, ProbeDetails(false, timeoutMs, "cancelled", failureKind = "cancelled"))
                    } else {
                        ProbeAttempt(target, probe(target.url, port, timeoutMs))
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
                    results.add(
                        ProbeAttempt(target, ProbeDetails(false, timeoutMs, "parallel_deadline", failureKind = "parallel_deadline"))
                    )
                    continue
                }
                try {
                    results.add(future.get(remaining, TimeUnit.MILLISECONDS))
                } catch (e: Exception) {
                    future.cancel(true)
                    results.add(
                        ProbeAttempt(
                            target,
                            ProbeDetails(
                                false,
                                timeoutMs,
                                "worker_error",
                                failureKind = "worker_error",
                                exceptionType = e.javaClass.simpleName
                            )
                        )
                    )
                }
            }
            return results
        } finally {
            pool.shutdownNow()
        }
    }

    private fun probe(target: String, port: Int, timeoutMs: Int): ProbeDetails {
        val urlStr = when {
            target.startsWith("http://") || target.startsWith("https://") -> target
            ServiceRepository.looksLikeIp(target) -> "http://" + target + "/"
            else -> "https://" + target + "/"
        }
        val start = SystemClock.elapsedRealtime()
        var phase = "connect"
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
                Log.d(TAG, "Probe HTTP status=" + code + " latency=" + ms)
                return ProbeDetails(
                    passed = false,
                    latencyMs = ms,
                    outcome = "http_error",
                    httpStatus = code,
                    failureKind = "http_status"
                )
            }

            val declared = conn.contentLengthLong
            var actual = 0L
            val limit = when {
                declared > 0L -> minOf(declared, 256 * 1024L)
                declared < 0L -> 64 * 1024L
                else -> 0L
            }
            if (limit > 0L) {
                phase = "read"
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
            return ProbeDetails(
                passed = ok,
                latencyMs = ms,
                outcome = if (ok) "pass" else "body_incomplete",
                httpStatus = code,
                bytesRead = actual,
                contentLength = declared,
                failureKind = if (ok) "" else "body_incomplete"
            )
        } catch (t: Throwable) {
            val ms = (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
            val kind = classifyProbeFailure(t, phase)
            val exceptionType = generateSequence(t) { it.cause }.take(8).lastOrNull()?.javaClass?.simpleName
                ?.take(48).orEmpty().ifBlank { t.javaClass.simpleName.take(48) }
            Log.d(TAG, "Probe failed: kind=" + kind + " exception=" + exceptionType + " latency=" + ms)
            return ProbeDetails(
                passed = false,
                latencyMs = ms,
                outcome = "network_error",
                failureKind = kind,
                exceptionType = exceptionType
            )
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }
}
