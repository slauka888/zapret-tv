package com.zapret.tv.data

import android.content.Context
import android.os.Build
import android.util.Log
import com.zapret.tv.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.security.MessageDigest

data class ApkInfo(
    val versionCode: Int,
    val versionName: String,
    val url: String,
    val notes: String,
    val sha256: String = ""
)

data class SmartTubeApkInfo(
    val name: String,
    val url: String,
    val sha256: String
)

data class UpdateReport(
    val listsChanged: Int,
    val sitesChanged: Int,
    val strategiesChanged: Boolean,
    val strategyCount: Int,
    val apkInfo: ApkInfo?,
    val errors: List<String>,
    val summary: String
)

/**
 * Downloads Flowseal lists, ByeDPIAndroid site/strategy lists and the optional
 * APK self-update manifest. All content is cached in filesDir with the bundled
 * assets as fallback.
 */
class UpdateManager(
    private val context: Context,
    private val prefs: Prefs,
    private val strategies: StrategyRepository
) {
    companion object {
        const val DEFAULT_LISTS_BASE = "https://raw.githubusercontent.com/Flowseal/zapret-discord-youtube/main/lists/"
        const val DEFAULT_STRATEGIES_URL = "https://raw.githubusercontent.com/romanvht/ByeDPIAndroid/master/app/src/main/assets/proxytest_strategies.list"
        const val DEFAULT_SITES_BASE = "https://raw.githubusercontent.com/romanvht/ByeDPIAndroid/master/app/src/main/assets/"
        val LIST_FILES = listOf("list-google.txt", "list-general.txt", "list-exclude.txt", "ipset-exclude.txt")
        val SITE_NAMES = listOf("youtube", "googlevideo", "discord", "telegram", "cloudflare", "social", "general")

        fun isNewerVersion(remote: String, current: String): Boolean {
            if (remote.isBlank()) return false
            val a = versionParts(remote)
            val b = versionParts(current)
            val n = maxOf(a.size, b.size)
            for (i in 0 until n) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }

        private fun versionParts(v: String): List<Int> =
            Regex("\\d+").findAll(v).map { it.value.toIntOrNull() ?: 0 }.toList()
    }

    data class FetchResult(val bytes: ByteArray?, val status: Int, val error: String?)

    @Volatile var checking: Boolean = false
        private set
    @Volatile var lastReport: UpdateReport? = null
        private set
    @Volatile var apkInfo: ApkInfo? = null
        private set
    @Volatile var apkMessage: String = ""
        private set
    @Volatile var downloading: Boolean = false
        private set
    @Volatile var downloadProgress: Int = -1
        private set
    @Volatile var downloadMessage: String = ""
        private set
    @Volatile var downloadError: String? = null
        private set
    @Volatile var lastCheckTime: Long = 0L
        private set

    private val listsDir: File get() = File(context.filesDir, "lists")
    private val sitesDir: File get() = File(context.filesDir, "sites")
    private val updatesDir: File get() = File(context.filesDir, "updates")
    private val strategiesSourceFile: File get() = File(context.filesDir, "strategies_remote_source.txt")

    val apkFile: File get() = File(updatesDir, "update.apk")
    val smartTubeApkFile: File get() = File(updatesDir, "smarttube.apk")

    /** SOCKS5-прокси ByeDPI (Вариант А), если режим прокси включён и прокси отвечает. Иначе NO_PROXY. */
    private fun socketProxy(): Proxy {
        if (!prefs.proxyMode) return Proxy.NO_PROXY
        val address = InetSocketAddress("127.0.0.1", prefs.proxyPort)
        return try {
            Socket().use { it.connect(address, 200) }
            Proxy(Proxy.Type.SOCKS, address)
        } catch (_: Exception) {
            Proxy.NO_PROXY
        }
    }

    init {
        ensureDirs()
        // If the downloaded APK matches the currently installed version, drop it.
        if (apkFile.exists() && prefs.apkReadyVersion == BuildConfig.VERSION_NAME) {
            try { apkFile.delete() } catch (_: Exception) {}
            prefs.apkReadyVersion = ""
        }
    }

    private fun ensureDirs() {
        listsDir.mkdirs()
        sitesDir.mkdirs()
        updatesDir.mkdirs()
    }

    fun fetch(url: String, timeoutMs: Int = 12000, maxBytes: Int = 3_000_000): FetchResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection(socketProxy()) as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", "ZapretTV/" + BuildConfig.VERSION_NAME)
            conn.setRequestProperty("Accept", "*/*")
            val code = conn.responseCode
            if (code !in 200..299) {
                return FetchResult(null, code, "HTTP $code")
            }
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16384)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return FetchResult(null, code, "ответ слишком большой")
                    out.write(buf, 0, n)
                }
            }
            FetchResult(out.toByteArray(), code, null)
        } catch (t: Throwable) {
            FetchResult(null, 0, t.message ?: t.javaClass.simpleName)
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun looksLikeText(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8).trimStart().lowercase()
        return !(head.startsWith("<!doctype") || head.startsWith("<html"))
    }

    private fun normalizeSha256(v: String): String =
        v.trim().removePrefix("sha256:").removePrefix("SHA256:").lowercase()

    /** Read the installed manifest versionCode, including debug output overrides. */
    private fun installedVersionCode(): Int = try {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else {
            packageInfo.versionCode
        }
    } catch (_: Exception) {
        BuildConfig.VERSION_CODE
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Perform a full content update check. Blocking; call from a worker thread. */
    fun checkAll(checkApk: Boolean = true): UpdateReport {
        checking = true
        val errors = ArrayList<String>()
        var listsChanged = 0
        var sitesChanged = 0
        var strategiesChanged = false
        var strategyCount = strategies.strategies.size
        val now = System.currentTimeMillis()
        val listsBase = prefs.listsBaseUrl.ifBlank { DEFAULT_LISTS_BASE }.let { if (it.endsWith("/")) it else "$it/" }
        val sitesBase = prefs.sitesBaseUrl.ifBlank { DEFAULT_SITES_BASE }.let { if (it.endsWith("/")) it else "$it/" }
        val strategiesUrl = prefs.strategiesUrl.ifBlank { DEFAULT_STRATEGIES_URL }

        try {
            ensureDirs()
            // 1. Flowseal host lists
            for (name in LIST_FILES) {
                val res = fetch(listsBase + name)
                val bytes = res.bytes
                if (bytes == null) {
                    if (res.status != 404) errors.add("$name: ${res.error}")
                    continue
                }
                if (!looksLikeText(bytes) || bytes.size > 2_000_000) {
                    errors.add("$name: не похоже на список")
                    continue
                }
                val file = File(listsDir, name)
                val old = if (file.exists()) try { file.readText(Charsets.UTF_8) } catch (_: Exception) { null } else null
                val text = String(bytes, Charsets.UTF_8)
                if (old == null || old != text) {
                    file.writeText(text, Charsets.UTF_8)
                    listsChanged++
                }
            }
            if (listsChanged > 0) prefs.listsUpdatedAt = now

            // 2. Site lists used by the strategy tester
            for (name in SITE_NAMES) {
                val res = fetch(sitesBase + "proxytest_$name.sites")
                val bytes = res.bytes
                if (bytes == null) {
                    if (res.status != 404) errors.add("proxytest_$name.sites: ${res.error}")
                    continue
                }
                if (!looksLikeText(bytes) || bytes.size > 500_000) continue
                val text = String(bytes, Charsets.UTF_8)
                val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
                if (lines.isEmpty()) continue
                val file = File(sitesDir, "$name.sites")
                val old = if (file.exists()) try { file.readText(Charsets.UTF_8) } catch (_: Exception) { null } else null
                if (old == null || old != text) {
                    file.writeText(text, Charsets.UTF_8)
                    sitesChanged++
                }
            }
            if (sitesChanged > 0) prefs.sitesUpdatedAt = now

            // 3. Strategy list
            val sres = fetch(strategiesUrl)
            val sbytes = sres.bytes
            if (sbytes == null) {
                errors.add("стратегии: ${sres.error}")
            } else if (looksLikeText(sbytes) && sbytes.size > 8) {
                val text = String(sbytes, Charsets.UTF_8)
                val oldSource = if (strategiesSourceFile.exists()) try { strategiesSourceFile.readText(Charsets.UTF_8) } catch (_: Exception) { "" } else ""
                if (oldSource.trim() != text.trim()) {
                    val count = strategies.updateFromContent(text, now)
                    if (count > 0) {
                        strategiesSourceFile.writeText(text, Charsets.UTF_8)
                        strategiesChanged = true
                        strategyCount = count
                        prefs.strategiesUpdatedAt = now
                    } else {
                        errors.add("стратегии: не удалось разобрать список")
                    }
                }
            } else {
                errors.add("стратегии: не похоже на список")
            }

            // 4. APK self-update manifest (optional)
            if (checkApk) checkApkManifest()
        } catch (t: Throwable) {
            errors.add(t.message ?: "неизвестная ошибка")
        } finally {
            checking = false
        }

        val summary = buildString {
            val parts = ArrayList<String>()
            if (listsChanged > 0) parts.add("списки: обновлено $listsChanged")
            if (sitesChanged > 0) parts.add("цели: обновлено $sitesChanged")
            if (strategiesChanged) parts.add("стратегии: обновлено ($strategyCount)")
            if (parts.isEmpty() && errors.isEmpty()) parts.add("всё актуально")
            append(parts.joinToString(" • "))
            if (errors.isNotEmpty()) append(" • ошибки: ").append(errors.take(2).joinToString("; "))
        }
        val report = UpdateReport(listsChanged, sitesChanged, strategiesChanged, strategyCount, apkInfo, errors, summary)
        lastReport = report
        lastCheckTime = now
        prefs.lastAutoUpdate = now
        return report
    }

    /**
     * Developer channel: select the newest published prerelease tagged dev-<versionCode>.
     * GitHub calculates the release-asset SHA-256; only a matching APK asset is accepted.
     */
    private fun parseDeveloperReleaseList(releases: JSONArray): ApkInfo? {
        val candidates = (0 until releases.length()).mapNotNull { index ->
            releases.optJSONObject(index)
        }.filter { release ->
            release.optBoolean("prerelease") &&
                !release.optBoolean("draft") &&
                release.optString("tag_name").startsWith("dev-")
        }.sortedByDescending { release ->
            release.optString("published_at").ifBlank { release.optString("created_at") }
        }

        val release = candidates.firstOrNull()
        if (release == null) {
            apkMessage = "Пока нет опубликованных Developer-сборок"
            return null
        }

        val versionCode = release.optString("tag_name").removePrefix("dev-").toIntOrNull()
        if (versionCode == null || versionCode <= 0) {
            apkMessage = "Некорректный номер Developer-сборки"
            return null
        }

        val assets = release.optJSONArray("assets") ?: JSONArray()
        var apkUrl = ""
        var sha256 = ""
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            if (asset.optString("name") == "zapret-tv-developer.apk") {
                apkUrl = asset.optString("browser_download_url").trim()
                sha256 = normalizeSha256(asset.optString("digest"))
                break
            }
        }
        if (!apkUrl.startsWith("https://", ignoreCase = true)) {
            apkMessage = "В Developer-релизе нет APK"
            return null
        }
        if (!sha256.matches(Regex("[0-9a-f]{64}"))) {
            apkMessage = "GitHub ещё не предоставил SHA-256 Developer APK"
            return null
        }

        val runNumber = (versionCode - 100000).coerceAtLeast(0)
        val baseVersion = BuildConfig.VERSION_NAME.substringBefore("-dev")
        return ApkInfo(
            versionCode = versionCode,
            versionName = "$baseVersion-dev.$runNumber",
            url = apkUrl,
            notes = release.optString("body"),
            sha256 = sha256
        )
    }

    /** Fetch and parse the configured APK manifest; sets apkInfo if newer. */
    fun checkApkManifest(): ApkInfo? {
        val url = prefs.apkManifestUrl.trim()
        if (url.isEmpty()) {
            apkInfo = null
            apkMessage = "URL манифеста обновлений не задан (Настройки → Обновления)"
            return null
        }
        val res = fetch(url, timeoutMs = 10000, maxBytes = 512_000)
        val bytes = res.bytes
        if (bytes == null) {
            apkInfo = null
            apkMessage = "Не удалось проверить обновление APK: ${res.error}"
            return null
        }
        return try {
            val payload = String(bytes, Charsets.UTF_8)
            val parsed = JSONTokener(payload).nextValue()
            val info = if (parsed is JSONArray) {
                parseDeveloperReleaseList(parsed)
            } else {
                val root = parsed as? JSONObject ?: throw IllegalArgumentException("Неверный формат манифеста")
                if (root.has("apkUrl")) {
                ApkInfo(
                    versionCode = root.optInt("versionCode", 0),
                    versionName = root.optString("versionName").trim().ifEmpty { root.optString("version") },
                    url = root.optString("apkUrl"),
                    notes = root.optString("notes"),
                    sha256 = normalizeSha256(root.optString("sha256"))
                )
            } else {
                // GitHub Releases API: /repos/<owner>/<repo>/releases/latest
                val tag = root.optString("tag_name").trim().trimStart('v', 'V')
                var apkUrl = ""
                var apkSha256 = ""
                val assets = root.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        val n = a.optString("name")
                        if (n.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = a.optString("browser_download_url")
                            val d = a.optString("digest")
                            if (d.startsWith("sha256:", ignoreCase = true)) apkSha256 = normalizeSha256(d)
                            break
                        }
                    }
                }
                ApkInfo(
                    versionCode = 0,
                    versionName = tag,
                    url = apkUrl,
                    notes = root.optString("body"),
                    sha256 = normalizeSha256(root.optString("sha256")).ifEmpty { apkSha256 }
                )
            }
            }
            if (info == null) {
                apkInfo = null
                if (apkMessage.isBlank()) apkMessage = "В канале нет доступной сборки"
                return null
            }
            when {
                info.url.isBlank() -> {
                    apkInfo = null
                    apkMessage = "В манифесте нет ссылки на APK"
                    null
                }
                !info.url.startsWith("https://", ignoreCase = true) -> {
                    apkInfo = null
                    apkMessage = "Ссылка на APK должна использовать HTTPS"
                    null
                }
                info.sha256.isEmpty() -> {
                    apkInfo = null
                    apkMessage = "В манифесте нет SHA-256, обновление отменено"
                    null
                }
                else -> {
                    val newer = if (info.versionCode > 0) info.versionCode > installedVersionCode()
                    else isNewerVersion(info.versionName, BuildConfig.VERSION_NAME)
                    if (newer) {
                        apkInfo = info
                        apkMessage = "Доступна версия ${info.versionName.ifBlank { info.versionCode.toString() }}"
                        info
                    } else {
                        apkInfo = null
                        apkMessage = "Установлена последняя версия"
                        null
                    }
                }
            }
        } catch (t: Throwable) {
            apkInfo = null
            apkMessage = "Ошибка разбора манифеста: ${t.message}"
            null
        }
    }

    fun prepareDownload() {
        downloadError = null
        downloadProgress = 0
        downloadMessage = "Подготовка загрузки…"
    }

    fun noteCancelling() {
        downloadMessage = "Отмена загрузки…"
    }

    /** Download APK synchronously; call from worker thread. */
    fun downloadApk(info: ApkInfo, cancelled: () -> Boolean = { false }): Boolean {
        if (downloading) return false
        downloading = true
        downloadProgress = 0
        downloadMessage = "Подключение…"
        downloadError = null
        val part = File(updatesDir, "update.apk.part")
        var conn: HttpURLConnection? = null
        try {
            ensureDirs()
            if (!info.url.startsWith("https://", ignoreCase = true)) throw IllegalStateException("Поддерживается только HTTPS")
            if (part.exists()) part.delete()
            conn = URL(info.url).openConnection(socketProxy()) as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", "ZapretTV/" + BuildConfig.VERSION_NAME)
            conn.setRequestProperty("Accept", "application/vnd.android.package-archive,*/*")
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(65536)
                    var done = 0L
                    var lastPercent = -1
                    while (true) {
                        if (cancelled()) {
                            downloadMessage = "Загрузка отменена"
                            downloadProgress = -1
                            return false
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPercent) {
                                lastPercent = pct
                                downloadProgress = pct
                                downloadMessage = "Загрузка… $pct% (${done / 1024} КБ)"
                            }
                        } else {
                            downloadMessage = "Загрузка… ${done / 1024} КБ"
                        }
                        if (done > 300L * 1024 * 1024) throw IllegalStateException("Файл слишком большой")
                    }
                }
            }
            // Validate minimal ZIP header ("PK\u0003\u0004").
            val header = ByteArray(4)
            java.io.FileInputStream(part).use { it.read(header) }
            if (header[0] != 'P'.code.toByte() || header[1] != 'K'.code.toByte()) {
                throw IllegalStateException("Файл не является APK")
            }
            if (part.length() < 100 * 1024) throw IllegalStateException("APK слишком маленький")
            val expectedSha = normalizeSha256(info.sha256)
            if (expectedSha.isEmpty()) throw IllegalStateException("Нет SHA-256 для проверки обновления")
            val actualSha = sha256Hex(part)
            if (actualSha != expectedSha) throw IllegalStateException("SHA-256 не совпадает с манифестом")
            val target = apkFile
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            prefs.apkReadyVersion = info.versionName.ifBlank { info.versionCode.toString() }
            prefs.apkReadyNotes = info.notes
            downloadProgress = 100
            downloadMessage = "APK готов к установке"
            return true
        } catch (t: Throwable) {
            try { if (part.exists()) part.delete() } catch (_: Exception) {}
            downloadError = t.message ?: "ошибка загрузки"
            downloadMessage = "Ошибка загрузки: ${downloadError}"
            downloadProgress = -1
            return false
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
            downloading = false
        }
    }

    fun deleteDownloadedApk() {
        try { if (apkFile.exists()) apkFile.delete() } catch (_: Exception) {}
        prefs.apkReadyVersion = ""
        prefs.apkReadyNotes = ""
        downloadProgress = -1
        downloadMessage = ""
        downloadError = null
    }

    /** Fetch the latest SmartTube release asset matching the device ABI and GitHub SHA-256 digest. */
    fun fetchSmartTubeApkInfo(): SmartTubeApkInfo? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("https://api.github.com/repos/yuliskov/SmartTube/releases/latest")
                .openConnection(socketProxy()) as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "ZapretTV/" + BuildConfig.VERSION_NAME)
            if (conn.responseCode !in 200..299) return null
            val root = JSONObject(String(conn.inputStream.use { it.readBytes() }, Charsets.UTF_8))
            val assets = root.optJSONArray("assets") ?: return null
            val apkAssets = (0 until assets.length()).mapNotNull { index ->
                assets.optJSONObject(index)?.takeIf {
                    it.optString("name").endsWith(".apk", ignoreCase = true)
                }
            }

            var selected: JSONObject? = null
            for (abi in Build.SUPPORTED_ABIS) {
                selected = apkAssets.firstOrNull {
                    it.optString("name").contains(abi, ignoreCase = true)
                }
                if (selected != null) break
            }
            if (selected == null) {
                selected = apkAssets.firstOrNull {
                    it.optString("name").contains("universal", ignoreCase = true)
                }
            }
            val asset = selected ?: return null
            val name = asset.optString("name").trim()
            val url = asset.optString("browser_download_url").trim()
            val digest = normalizeSha256(asset.optString("digest"))
            if (!url.startsWith("https://", ignoreCase = true)) return null
            if (!digest.matches(Regex("[0-9a-f]{64}"))) {
                Log.e("ZapretTV", "SmartTube asset has no valid SHA-256 digest: $name")
                return null
            }
            Log.d("ZapretTV", "SmartTube asset selected: $name")
            SmartTubeApkInfo(name = name, url = url, sha256 = digest)
        } catch (e: Exception) {
            Log.e("ZapretTV", "Unable to read SmartTube release metadata", e)
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /**
     * Download a SmartTube release asset and verify the GitHub SHA-256 digest.
     * Call from a worker thread. Returns the target file on success, null on failure.
     */
    fun downloadSmartTubeApk(
        info: SmartTubeApkInfo,
        cancelled: () -> Boolean = { false },
        onProgress: ((Int, String) -> Unit)? = null
    ): File? {
        if (downloading) return null
        downloading = true
        downloadProgress = 0
        downloadMessage = "Подключение к GitHub…"
        downloadError = null
        val target = smartTubeApkFile
        val part = File(updatesDir, "smarttube.apk.part")
        var conn: HttpURLConnection? = null
        try {
            ensureDirs()
            if (!info.url.startsWith("https://", ignoreCase = true)) {
                throw IllegalStateException("Поддерживается только HTTPS")
            }
            val expectedSha = normalizeSha256(info.sha256)
            if (!expectedSha.matches(Regex("[0-9a-f]{64}"))) {
                throw IllegalStateException("Нет корректного SHA-256 для SmartTube")
            }
            if (part.exists()) part.delete()
            if (target.exists()) target.delete()
            // SmartTube APK download does NOT need ByeDPI desync — it's just a file download.
            // ByeDPI TLS desync would break the HTTPS handshake to GitHub assets.
            conn = URL(info.url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 25000
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", "ZapretTV/" + BuildConfig.VERSION_NAME)
            conn.setRequestProperty("Accept", "application/vnd.android.package-archive,*/*")
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(65536)
                    var done = 0L
                    var lastPercent = -1
                    while (true) {
                        if (cancelled()) {
                            downloadMessage = "Загрузка отменена"
                            downloadProgress = -1
                            onProgress?.invoke(-1, downloadMessage)
                            return null
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPercent) {
                                lastPercent = pct
                                downloadProgress = pct
                                downloadMessage = "Загрузка SmartTube… $pct% (${done / 1024} КБ)"
                                onProgress?.invoke(pct, downloadMessage)
                            }
                        } else {
                            downloadMessage = "Загрузка SmartTube… ${done / 1024} КБ"
                            onProgress?.invoke(-1, downloadMessage)
                        }
                        if (done > 300L * 1024 * 1024) throw IllegalStateException("Файл слишком большой")
                    }
                }
            }
            // Validate minimal ZIP header ("PK\u0003\u0004").
            val header = ByteArray(4)
            java.io.FileInputStream(part).use { it.read(header) }
            if (header[0] != 'P'.code.toByte() || header[1] != 'K'.code.toByte()) {
                throw IllegalStateException("Файл не является APK")
            }
            if (part.length() < 100 * 1024) throw IllegalStateException("APK слишком маленький")
            val actualSha = sha256Hex(part)
            if (actualSha != expectedSha) {
                throw IllegalStateException("SHA-256 SmartTube не совпадает с GitHub digest")
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            downloadProgress = 100
            downloadMessage = "SmartTube APK проверен по SHA-256 и готов к установке"
            onProgress?.invoke(100, downloadMessage)
            return target
        } catch (t: Throwable) {
            try { if (part.exists()) part.delete() } catch (_: Exception) {}
            downloadError = t.message ?: "ошибка загрузки"
            downloadMessage = "Ошибка загрузки SmartTube: ${downloadError}"
            downloadProgress = -1
            onProgress?.invoke(-1, downloadMessage)
            return null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
            downloading = false
        }
    }
}
