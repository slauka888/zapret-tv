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
            "packetsForwarded", "tunnelExitCode"
        )
        val compactMetrics = JSONObject()
        metricKeys.forEach { key -> if (metrics.has(key)) compactMetrics.put(key, metrics.optLong(key)) }
        root.put("m", compactMetrics)

        val payload = "ZAPRET-TV-DIAG/1\n" + root.toString()
        if (payload.toByteArray(Charsets.UTF_8).size <= QR_MAX_UTF8_BYTES) return payload

        // Keep the QR useful even on unusually long strategy names or device models.
        root.remove("s")
        root.remove("n")
        val reduced = "ZAPRET-TV-DIAG/1\n" + root.toString()
        if (reduced.toByteArray(Charsets.UTF_8).size <= QR_MAX_UTF8_BYTES) return reduced

        // Final fallback: essential version, mode, result and tunnel counters only.
        val minimal = JSONObject().apply {
            put("v", BuildConfig.VERSION_NAME)
            put("vc", BuildConfig.VERSION_CODE)
            put("sdk", Build.VERSION.SDK_INT)
            put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
            put("mode", if (AppController.prefs.proxyMode) "proxy" else "vpn")
            put("quic", AppController.prefs.blockQuic)
            put("ipv6", AppController.prefs.ipv6)
            put("test", AppController.prefs.lastTestSummary.take(140))
            put("m", compactMetrics)
        }
        return "ZAPRET-TV-DIAG/1\n" + minimal.toString()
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
