package com.zapret.tv.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Small privacy-safe diagnostic journal shared by the UI and the :vpn process.
 * Only explicitly allow-listed values are persisted; host names, IP addresses,
 * SSIDs, packet contents and credentials are never accepted as event fields.
 */
object DiagnosticStore {
    private const val EVENTS_FILE = "diagnostic-events.jsonl"
    private const val METRICS_FILE = "diagnostic-vpn-metrics.json"
    private const val LOCK_FILE = "diagnostic-store.lock"
    private const val MAX_EVENTS = 160

    private val processLock = Any()

    private val allowedKeys = setOf(
        "phase", "status", "code", "exception", "count", "durationMs",
        "strategyId", "passed", "total", "avgMs", "enabled", "reason"
    )

    fun record(
        context: Context,
        component: String,
        event: String,
        fields: Map<String, String> = emptyMap()
    ) {
        val safe = JSONObject().apply {
            put("at", System.currentTimeMillis())
            put("component", cleanToken(component))
            put("event", cleanToken(event))
            for ((key, value) in fields) {
                if (key !in allowedKeys) continue
                put(key, cleanValue(value))
            }
        }
        withLock(context) {
            val file = File(context.filesDir, EVENTS_FILE)
            val lines = if (file.exists()) {
                try { file.readLines(Charsets.UTF_8).takeLast(MAX_EVENTS - 1) }
                catch (_: Exception) { emptyList() }
            } else emptyList()
            try {
                file.writeText((lines + safe.toString()).joinToString("\n", postfix = "\n"), Charsets.UTF_8)
            } catch (_: Exception) {
            }
        }
    }

    fun saveVpnMetrics(context: Context, values: Map<String, Long>) {
        val safe = JSONObject().apply {
            put("updatedAt", System.currentTimeMillis())
            for ((key, value) in values) {
                if (key.matches(Regex("[a-zA-Z][a-zA-Z0-9]{0,31}"))) {
                    put(key, if (key == "tunnelExitCode") value else value.coerceAtLeast(0L))
                }
            }
        }
        withLock(context) {
            try {
                File(context.filesDir, METRICS_FILE).writeText(safe.toString(), Charsets.UTF_8)
            } catch (_: Exception) {
            }
        }
    }

    fun vpnMetrics(context: Context): JSONObject = withLock(context) {
        try {
            val file = File(context.filesDir, METRICS_FILE)
            if (file.exists()) JSONObject(file.readText(Charsets.UTF_8)) else JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }
    }

    fun recentEvents(context: Context, limit: Int = 60): JSONArray = withLock(context) {
        val result = JSONArray()
        try {
            val file = File(context.filesDir, EVENTS_FILE)
            if (file.exists()) {
                file.readLines(Charsets.UTF_8).takeLast(limit.coerceIn(1, MAX_EVENTS)).forEach { line ->
                    try { result.put(JSONObject(line)) } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {
        }
        result
    }

    private fun cleanToken(value: String): String =
        value.lowercase().filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }.take(48)

    private fun cleanValue(value: String): String =
        value.filter { it.isLetterOrDigit() || it in " _-.:/" }.take(80)

    private fun <T> withLock(context: Context, block: () -> T): T = synchronized(processLock) {
        val lockFile = File(context.filesDir, LOCK_FILE)
        val raf = try {
            RandomAccessFile(lockFile, "rw")
        } catch (_: Exception) {
            return@synchronized block()
        }
        val fileLock = try {
            raf.channel.lock()
        } catch (_: Exception) {
            try { raf.close() } catch (_: Exception) {}
            return@synchronized block()
        }
        try {
            block()
        } finally {
            try { fileLock.release() } catch (_: Exception) {}
            try { raf.close() } catch (_: Exception) {}
        }
    }
}
