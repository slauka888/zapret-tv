package com.zapret.tv.core

import android.content.Context
import android.os.Build
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Small bounded event log for support diagnostics.
 *
 * It deliberately records only app-generated event names and numeric/state details.
 * SNI, destination addresses, DNS names, URLs and packet payloads are never passed
 * to this logger. No network upload is performed.
 */
object DiagnosticsLogger {
    private const val MAX_LOG_BYTES = 512 * 1024L

    @Volatile
    private var currentLogName = "events.ndjson"

    @Volatile
    private var previousLogName = "events-previous.ndjson"

    private val lock = Any()

    @Volatile
    private var logDirectory: File? = null

    private val urlPattern = Regex("""(?i)https?://\S+""")
    private val ipv4Pattern = Regex("""(?<![\d.])(?:\d{1,3}\.){3}\d{1,3}(?![\d.])""")
    private val ipv6Pattern = Regex("""(?i)(?<![0-9a-f])(?:[0-9a-f]{1,4}:){2,}[0-9a-f:]{0,}(?![0-9a-f])""")
    private val hostPattern = Regex("""(?i)\b(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}\b""")
    private val secretPattern = Regex("""(?i)\b(token|authorization|password|passwd|secret|api[_-]?key)\b\s*[:=]\s*[^,\s;]+""")
    private val deviceIdPattern = Regex("""(?i)\b(ssid|bssid|mac|serial|android.?id)\b\s*[:=]\s*[^,\s;]+""")

    fun init(context: Context) {
        val directory = File(context.filesDir, "diagnostics")
        if (!directory.exists() && !directory.mkdirs()) return
        val processSuffix = Process.myPid().toString()
        currentLogName = "events-" + processSuffix + ".ndjson"
        previousLogName = "events-" + processSuffix + "-previous.ndjson"
        pruneLogs(directory)
        logDirectory = directory
        event(
            "app.started",
            "sdk=${Build.VERSION.SDK_INT};abi=${Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"}"
        )
    }

    fun event(name: String, detail: String = "") {
        val directory = logDirectory ?: return
        val safeName = name.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(64)
        val safeDetail = redactDetails(detail).take(512)
        val line = JSONObject()
            .put("at", System.currentTimeMillis())
            .put("event", safeName)
            .put("detail", safeDetail)
            .toString() + "\n"

        synchronized(lock) {
            try {
                val current = File(directory, currentLogName)
                if (current.exists() && current.length() >= MAX_LOG_BYTES) {
                    val previous = File(directory, previousLogName)
                    if (previous.exists()) previous.delete()
                    current.renameTo(previous)
                }
                FileOutputStream(current, true).bufferedWriter(Charsets.UTF_8).use { it.write(line) }
            } catch (_: Exception) {
                // Diagnostics must never interfere with VPN/network operation.
            }
        }
    }

    internal fun redactDetails(value: String): String {
        return value
            .replace(urlPattern, "<url>")
            .replace(ipv4Pattern, "<ip>")
            .replace(ipv6Pattern, "<ipv6>")
            .replace(secretPattern) { "${it.groupValues[1]}=<redacted>" }
            .replace(deviceIdPattern) { "${it.groupValues[1]}=<redacted>" }
            .replace(hostPattern, "<host>")
            .take(512)
    }

    /** Creates a local ZIP. The fixed filename is exposed read-only by ApkFileProvider. */
    fun export(context: Context): File {
        val directory = logDirectory ?: File(context.filesDir, "diagnostics").apply { mkdirs() }
        val outputDirectory = File(context.cacheDir, "diagnostic-share").apply { mkdirs() }
        val output = File(outputDirectory, "zapret-diagnostics.zip")

        synchronized(lock) {
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val abis = JSONArray().apply { Build.SUPPORTED_ABIS.forEach { put(it) } }
            val metadata = JSONObject()
                .put("package", context.packageName)
                .put("versionName", packageInfo.versionName ?: "unknown")
                .put("manufacturer", Build.MANUFACTURER ?: "unknown")
                .put("model", Build.MODEL ?: "unknown")
                .put("androidRelease", Build.VERSION.RELEASE ?: "unknown")
                .put("sdkInt", Build.VERSION.SDK_INT)
                .put("supportedAbis", abis)
                .put("exportedAt", System.currentTimeMillis())
                .put(
                    "privacy",
                    "Local diagnostic events only. No IP addresses, domains, DNS queries, URLs, credentials or packet payloads."
                )

            ZipOutputStream(BufferedOutputStream(FileOutputStream(output))).use { zip ->
                zip.putNextEntry(ZipEntry("device.json"))
                zip.write(metadata.toString(2).toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                val logs = directory.listFiles { file ->
                    file.isFile && file.name.startsWith("events-") && file.name.endsWith(".ndjson")
                }.orEmpty().sortedBy { it.name }
                for (file in logs) addLog(zip, file, file.name)
            }
        }
        return output
    }

    /** Keep a bounded number of per-process log segments. */
    private fun pruneLogs(directory: File) {
        try {
            val files = directory.listFiles { file ->
                file.isFile && file.name.startsWith("events-") && file.name.endsWith(".ndjson")
            }.orEmpty().sortedByDescending { it.lastModified() }
            files.drop(8).forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    private fun addLog(zip: ZipOutputStream, file: File, entryName: String) {
        if (!file.isFile) return
        zip.putNextEntry(ZipEntry(entryName))
        FileInputStream(file).use { it.copyTo(zip) }
        zip.closeEntry()
    }
}
