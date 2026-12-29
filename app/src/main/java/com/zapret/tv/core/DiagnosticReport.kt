package com.zapret.tv.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.zapret.tv.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds shareable diagnostics without personal network identifiers.
 * IP addresses, SSID/BSSID, serial numbers, host names and packet payloads
 * are intentionally excluded.
 */
object DiagnosticReport {
    private const val QR_MAX_UTF8_BYTES = 1450

    fun full(context: Context): String {
        val root = base(context, compact = false)
        val results = JSONArray()
        AppController.strategies.results.values
            .sortedWith(compareByDescending<com.zapret.tv.data.StrategyResult> { it.updatedAt }.thenByDescending { it.score })
            .take(30)
            .forEach { result ->
                results.put(JSONObject().apply {
                    put("id", result.strategyId)
                    put("passed", result.passed)
                    put("total", result.total)
                    put("avgMs", result.avgMs)
                    put("score", result.score)
                    put("updatedAt", result.updatedAt)
                })
            }
        root.put("strategyResults", results)
        root.put("vpnMetrics", DiagnosticStore.vpnMetrics(context))
        root.put("events", DiagnosticStore.recentEvents(context, 100))
        return root.toString(2)
    }

    fun qrPayload(context: Context): String {
        val root = base(context, compact = true)
        val metrics = DiagnosticStore.vpnMetrics(context)
        val metricKeys = arrayOf(
            "quic4Blocked", "quic6Blocked", "dnsQueries", "dohSuccess",
            "dohFailure", "dnsFallback", "ipv6Blocked", "ipv6Forwarded",
            "packetsForwarded", "dotForwarded", "tunnelExitCode"
        )
        val compactMetrics = JSONObject()
        metricKeys.forEach { key -> if (metrics.has(key)) compactMetrics.put(key, metrics.optLong(key)) }
        root.put("m", compactMetrics)

        // Keep a small tail of useful probe/tunnel events in the QR payload.
        // No hostnames, IPs, exception messages or packet data are stored here.
        val sourceEvents = DiagnosticStore.recentEvents(context, 48)
        val compactEvents = JSONArray()
        for (index in sourceEvents.length() - 1 downTo 0) {
            if (compactEvents.length() >= 6) break
            val event = sourceEvents.optJSONObject(index) ?: continue
            val name = event.optString("event")
            if (!name.startsWith("probe_") &&
                name !in setOf(
                    "probe_failure_group", "strategy_result", "autotest_finished",
                    "packet_pipeline_error", "hev_tunnel_exit", "dns_fallback_error"
                )
            ) continue
            compactEvents.put(JSONObject().apply {
                put("e", name.take(24))
                listOf("strategyId", "phase", "code", "exception", "passed", "total", "count", "durationMs")
                    .forEach { key ->
                        if (event.has(key)) {
                            val value = event.opt(key)
                            put(key.take(12), if (value is String) value.take(20) else value)
                        }
                    }
            })
        }
        root.put("events", compactEvents)

        fun encoded(value: JSONObject): String = "ZAPRET-TV-DIAG/1\n" + value.toString()
        var payload = encoded(root)
        if (payload.toByteArray(Charsets.UTF_8).size <= QR_MAX_UTF8_BYTES) return payload

        // Shrink optional device and traffic detail but retain the failure signal.
        root.remove("createdAt")
        root.remove("traffic")
        root.remove("services")
        root.optJSONObject("device")?.apply {
            remove("manufacturer")
            remove("model")
        }
        root.optJSONObject("state")?.remove("selectedStrategyName")
        payload = encoded(root)
        if (payload.toByteArray(Charsets.UTF_8).size <= QR_MAX_UTF8_BYTES) return payload

        // Final fallback: version, runtime flags, summary, compact VPN counters and events.
        val minimal = JSONObject().apply {
            put("v", BuildConfig.VERSION_NAME)
            put("vc", BuildConfig.VERSION_CODE)
            put("sdk", Build.VERSION.SDK_INT)
            put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
            put("mode", if (AppController.prefs.proxyMode) "proxy" else "vpn")
            put("quic", AppController.prefs.blockQuic)
            put("ipv6", AppController.prefs.ipv6)
            put("strategy", AppController.strategies.selected().id)
            put("test", AppController.prefs.lastTestSummary.take(140))
            put("m", compactMetrics)
            put("events", compactEvents)
        }
        payload = encoded(minimal)
        if (payload.toByteArray(Charsets.UTF_8).size <= QR_MAX_UTF8_BYTES) return payload

        // Extremely defensive fallback for pathological strategy names or event data.
        compactEvents.put(JSONObject().put("e", "qr_payload_truncated"))
        minimal.remove("events")
        minimal.put("events", JSONArray().put(JSONObject().put("e", "qr_payload_truncated")))
        return encoded(minimal)
    }

    private fun base(context: Context, compact: Boolean): JSONObject {
        val prefs = AppController.prefs
        val selected = AppController.strategies.selected()
        val stats = AppController.traffic.stats()
        val network = networkType(context)
        val root = JSONObject()
        root.put("schema", "zapret-tv-diagnostics/v1")
        root.put("createdAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date()))
        root.put("app", JSONObject().apply {
            put("version", BuildConfig.VERSION_NAME)
            put("versionCode", BuildConfig.VERSION_CODE)
            put("package", BuildConfig.APPLICATION_ID)
        })
        root.put("device", JSONObject().apply {
            put("manufacturer", Build.MANUFACTURER.orEmpty().take(40))
            put("model", Build.MODEL.orEmpty().take(60))
            put("android", Build.VERSION.RELEASE.orEmpty())
            put("api", Build.VERSION.SDK_INT)
            put("abi", Build.SUPPORTED_ABIS.take(3).joinToString(","))
        })
        root.put("network", network)
        root.put("state", JSONObject().apply {
            put("vpn", AppController.vpnState.name)
            put("proxy", AppController.proxyState.name)
            put("testing", AppController.testing)
            put("proxyMode", prefs.proxyMode)
            put("proxyOnly", prefs.proxyOnly)
            put("blockQuic", prefs.blockQuic)
            put("ipv6", prefs.ipv6)
            put("dns", if (prefs.dns == "1.1.1.1") "default" else "custom")
            put("selectedStrategy", selected.id)
            put("selectedStrategyName", selected.name.take(80))
        })
        root.put("strategies", JSONObject().apply {
            put("available", AppController.strategies.strategies.size)
            put("enabled", AppController.strategies.enabledStrategiesList().size)
            put("resultsStored", AppController.strategies.results.size)
            if (!compact) put("selectedArgs", selected.args.take(180))
        })
        root.put("services", JSONArray().apply {
            AppController.services.all().filter { AppController.services.isEnabled(it.id) }
                .forEach { put(it.id) }
        })
        root.put("test", JSONObject().apply {
            put("lastAt", prefs.lastTestAt)
            put("summary", prefs.lastTestSummary.take(240))
            put("timeoutMs", prefs.testTimeoutMs)
        })
        root.put("traffic", JSONObject().apply {
            put("started", stats.totalStarted)
            put("active", stats.active)
            put("ok", stats.ok)
            put("bypass", stats.bypass)
            put("blocked", stats.blocked)
            put("failed", stats.failed)
        })
        return root
    }

    private fun networkType(context: Context): String {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return "offline"
            val caps = cm.getNetworkCapabilities(network) ?: return "unknown"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                else -> "other"
            }
        } catch (_: Exception) {
            "unknown"
        }
    }
}
