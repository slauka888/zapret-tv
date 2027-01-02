package com.zapret.tv.data

import android.content.Context
import org.json.JSONArray
import java.io.File

/**
 * Service catalog and Flowseal host-list handling.
 *
 * Enabled services select the priority and targets of the built-in strategy
 * test and provide tags for the traffic analyzer. The bypass itself works for
 * all traffic that goes through the VPN.
 */
class ServiceRepository(private val context: Context, private val prefs: Prefs) {

    private val builtins = ArrayList<ServiceDef>()
    private val siteCache = HashMap<String, List<String>>()
    private var custom = ArrayList<CustomService>()

    init {
        reload()
    }

    @Synchronized
    fun reload() {
        siteCache.clear()
        custom = parseCustom(prefs.customServicesJson)
        builtins.clear()
        builtins.addAll(buildBuiltins())
    }

    @Synchronized
    fun all(): List<ServiceDef> = builtins + custom.map { c ->
        ServiceDef(
            id = c.id,
            name = c.name,
            desc = "Свой сервис • домены и IP",
            domains = c.domains,
            curatedSites = c.domains.take(6),
            builtin = false,
            priority = 65
        )
    }

    @Synchronized
    fun customServices(): List<CustomService> = ArrayList(custom)

    @Synchronized
    fun isEnabled(id: String): Boolean = prefs.enabledServices.contains(id)

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) {
        val set = HashSet(prefs.enabledServices)
        if (enabled) set.add(id) else set.remove(id)
        prefs.enabledServices = set
    }

    @Synchronized
    fun customEnabled(): Boolean = custom.any { isEnabled(it.id) }

    @Synchronized
    fun addCustom(name: String, domains: List<String>): CustomService {
        val id = "custom-" + System.currentTimeMillis()
        val c = CustomService(id, name.trim().ifBlank { "Мой сервис" }, domains)
        custom.add(c)
        persistCustom()
        setEnabled(id, true)
        return c
    }

    @Synchronized
    fun updateCustom(id: String, name: String, domains: List<String>): CustomService? {
        val idx = custom.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val c = custom[idx].copy(name = name.trim().ifBlank { "Мой сервис" }, domains = domains)
        custom[idx] = c
        persistCustom()
        return c
    }

    @Synchronized
    fun deleteCustom(id: String) {
        custom.removeAll { it.id == id }
        persistCustom()
        setEnabled(id, false)
    }

    private fun persistCustom() {
        val arr = JSONArray()
        for (c in custom) arr.put(c.toJson())
        prefs.customServicesJson = arr.toString()
    }

    private fun parseCustom(json: String): ArrayList<CustomService> {
        val list = ArrayList<CustomService>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val c = CustomService.fromJson(arr.getJSONObject(i))
                if (c.id.isNotBlank()) list.add(c)
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun buildBuiltins(): List<ServiceDef> {
        val googleList = parseHosts(readList("list-google.txt"))
        val generalList = parseHosts(readList("list-general.txt"))

        val youtubeDomains = listOf(
            "youtube.com", "youtu.be", "googlevideo.com", "ytimg.com", "ggpht.com",
            "youtube-nocookie.com", "youtubekids.com", "youtube.googleapis.com",
            "youtubei.googleapis.com", "youtubeembeddedplayer.googleapis.com",
            "wide-youtube.l.google.com", "youtube-ui.l.google.com",
            "yt3.googleusercontent.com", "yt4.ggpht.com", "yt3.ggpht.com",
            "yt-video-upload.l.google.com", "jnn-pa.googleapis.com"
        )
        val discordDomains = listOf(
            "discord.com", "discord.gg", "discord.app", "discord.co", "discord.dev",
            "discord.gift", "discord.gifts", "discord.media", "discord.new", "discord.store",
            "discord.design", "discord.status", "discordcdn.com", "discordapp.com",
            "discordapp.net", "discord-activities.com", "discordactivities.com",
            "discordmerch.com", "discordpartygames.com", "discordsays.com", "discordsez.com",
            "discordstatus.com", "dis.gd"
        )
        val telegramDomains = listOf(
            "telegram.org", "telegram.me", "t.me", "telegram.dog", "telegra.ph",
            "telesco.pe", "cdn-telegram.org", "telegram-cdn.org", "telegram.space",
            "telegramapi.org", "tg-me.com"
        )
        val googleStatic = listOf(
            "google.com", "google.ru", "googleapis.com", "gstatic.com", "googleusercontent.com",
            "googlesyndication.com", "googleadservices.com", "doubleclick.net",
            "google-analytics.com", "googletagmanager.com", "gvt1.com", "gvt2.com",
            "android.com", "withgoogle.com", "goo.gl", "g.co", "google.co.uk", "google.de",
            "google.fr", "google.kz", "google.by", "google.com.ua", "google.pl"
        )
        val cloudflareDomains = listOf(
            "cloudflare.com", "cloudflare.net", "cloudflare-dns.com", "cloudflare-ech.com",
            "cloudflareaccess.com", "cloudflareapps.com", "cloudflarebolt.com",
            "cloudflareclient.com", "cloudflareinsights.com", "cloudflareok.com",
            "cloudflarepartners.com", "cloudflareportal.com", "cloudflarepreview.com",
            "cloudflareresolve.com", "cloudflaressl.com", "cloudflarestatus.com",
            "cloudflarestorage.com", "cloudflarestream.com", "cloudflaretest.com",
            "cloudfront.net", "chatgpt.com", "openai.com", "anthropic.com", "claude.ai",
            "perplexity.ai", "encryptedsni.com"
        )
        val socialDomains = listOf(
            "instagram.com", "cdninstagram.com", "facebook.com", "fb.com", "fb.me",
            "fbcdn.net", "messenger.com", "meta.com", "threads.net", "threads.com",
            "whatsapp.com", "whatsapp.net", "x.com", "twitter.com", "twimg.com", "t.co",
            "snapchat.com", "snap.com", "linkedin.com", "licdn.com", "reddit.com", "redd.it",
            "soundcloud.com", "pinterest.com", "medium.com", "proton.me", "signal.org"
        )
        val generalStatic = listOf(
            "rutracker.org", "nnmclub.to", "rutor.org", "nyaa.si", "speedtest.net", "ookla.com"
        )

        return listOf(
            ServiceDef(
                id = "youtube",
                name = "YouTube",
                desc = "Видео, Shorts и трансляции • главный приоритет",
                domains = (youtubeDomains + googleList.filter { it.contains("youtube") || it.contains("yt") || it.contains("ggpht") }).distinct(),
                siteAssets = listOf("youtube", "googlevideo"),
                curatedSites = listOf(
                    "https://www.youtube.com/generate_204",
                    "https://redirector.googlevideo.com/generate_204",
                    "https://manifest.googlevideo.com/generate_204",
                    "youtubei.googleapis.com", "i.ytimg.com", "youtu.be",
                    "www.youtube.com", "youtube.com"
                ),
                priority = 100
            ),
            ServiceDef(
                id = "discord",
                name = "Discord",
                desc = "Голос, чаты и вложения",
                domains = discordDomains,
                siteAssets = listOf("discord"),
                priority = 80
            ),
            ServiceDef(
                id = "telegram",
                name = "Telegram",
                desc = "Web, API и CDN Telegram",
                domains = telegramDomains,
                siteAssets = listOf("telegram"),
                priority = 70
            ),
            ServiceDef(
                id = "google",
                name = "Google",
                desc = "Поиск, Play Market и сервисы Google",
                domains = googleStatic,
                curatedSites = listOf(
                    "www.google.com", "play.google.com", "fonts.googleapis.com",
                    "www.gstatic.com", "mail.google.com", "accounts.google.com"
                ),
                priority = 60
            ),
            ServiceDef(
                id = "cloudflare",
                name = "Cloudflare и AI",
                desc = "Cloudflare, ChatGPT, Claude и другие",
                domains = cloudflareDomains,
                siteAssets = listOf("cloudflare"),
                priority = 50
            ),
            ServiceDef(
                id = "social",
                name = "Соцсети",
                desc = "Instagram, X, Facebook, LinkedIn и другие",
                domains = socialDomains,
                siteAssets = listOf("social"),
                priority = 40
            ),
            ServiceDef(
                id = "general",
                name = "Прочие ресурсы",
                desc = "Общий список Flowseal: торренты, трекеры и другое",
                domains = (generalStatic + generalList).distinct(),
                siteAssets = listOf("general"),
                priority = 10
            )
        )
    }

    private fun readList(name: String): String {
        val file = File(File(context.filesDir, "lists"), name)
        if (file.exists() && file.length() > 0) {
            try {
                return file.readText(Charsets.UTF_8)
            } catch (_: Exception) {
            }
        }
        return try {
            context.assets.open("lists/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseHosts(text: String): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in text.lineSequence()) {
            var line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            if (line.contains("://")) line = line.substringAfter("://")
            line = line.substringBefore('/').substringBefore(' ')
            while (line.startsWith("^") || line.startsWith("*") || line.startsWith(".")) {
                line = line.substring(1)
            }
            line = line.trimEnd('.').lowercase()
            if (line.isEmpty() || line.contains(":") || line.contains("/")) continue
            if (!line.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }) continue
            if (!line.contains('.')) continue
            out.add(line)
        }
        return out.toList()
    }

    fun loadSiteAsset(name: String): List<String> {
        synchronized(siteCache) {
            siteCache[name]?.let { return it }
        }
        val text = try {
            val file = File(File(context.filesDir, "sites"), "$name.sites")
            if (file.exists() && file.length() > 0) file.readText(Charsets.UTF_8)
            else context.assets.open("sites/$name.sites").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            ""
        }
        val list = text.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { it.substringAfter("://").substringBefore('/') }
            .filter { it.isNotEmpty() }
            .distinct().toList()
        synchronized(siteCache) { siteCache[name] = list }
        return list
    }

    private fun candidatesFor(service: ServiceDef): List<String> {
        val out = LinkedHashSet<String>()
        for (s in service.curatedSites) {
            val clean = s.trim()
            if (clean.isNotEmpty()) out.add(clean)
        }
        for (asset in service.siteAssets) {
            if (service.id == "youtube" && asset == "googlevideo") {
                // Curated targets are more reliable than random edge hosts.
                continue
            }
            for (s in loadSiteAsset(asset)) out.add(s)
        }
        if (!service.builtin) {
            for (d in service.domains) out.add(d)
        }
        return out.toList()
    }

    fun targetCount(service: ServiceDef): Int = candidatesFor(service).size

    /** Targets for the strategy test: enabled services, highest priority first. */
    @Synchronized
    fun testTargets(): List<String> {
        val services = all()
        val enabled = services.filter { isEnabled(it.id) }.sortedByDescending { it.priority }
        val chosen = services.filter { it.id == "youtube" }
        val pools = (enabled.ifEmpty { chosen }).map { cand -> LinkedHashSet(candidatesFor(cand)) }
        val result = LinkedHashSet<String>()
        val maxTotal = 12
        if (pools.isEmpty()) {
            return listOf(
                "https://www.youtube.com/generate_204",
                "https://redirector.googlevideo.com/generate_204",
                "youtu.be", "i.ytimg.com"
            )
        }
        // Primary (highest priority) service gets up to 6 probes, others 3 each.
        for ((index, pool) in pools.withIndex()) {
            val take = if (index == 0) 6 else 3
            val it = pool.iterator()
            var n = 0
            while (n < take && it.hasNext() && result.size < maxTotal) {
                result.add(it.next())
                it.remove()
                n++
            }
        }
        // Fill remaining slots round-robin.
        var added = true
        while (added && result.size < maxTotal) {
            added = false
            for (pool in pools) {
                if (result.size >= maxTotal) break
                val it = pool.iterator()
                if (it.hasNext()) {
                    result.add(it.next())
                    it.remove()
                    added = true
                }
            }
        }
        return result.toList()
    }

    @Synchronized
    fun tagFor(host: String, ip: String): String {
        val key = (host.ifBlank { ip }).trim().trimEnd('.').lowercase()
        if (key.isEmpty()) return "Другое"
        // Custom services take precedence.
        for (c in custom) {
            if (matchesAny(key, c.domains)) return c.name
        }
        for (s in builtins) {
            if (matchesAny(key, s.domains)) return s.name
        }
        return "Другое"
    }

    private fun matchesAny(key: String, domains: List<String>): Boolean {
        for (raw in domains) {
            val d = raw.trim().trimEnd('.').lowercase()
            if (d.isEmpty()) continue
            if (key == d || key.endsWith(".$d")) return true
        }
        return false
    }

    companion object {
        /** Normalize user-entered domains/IPs (one per line, comma or space separated). */
        fun sanitizeDomains(input: String): List<String> {
            val out = LinkedHashSet<String>()
            val tokens = input.split('\n', ',', ';', ' ', '\t')
            for (raw in tokens) {
                var t = raw.trim()
                if (t.isEmpty() || t.startsWith("#")) continue
                if (t.contains("://")) t = t.substringAfter("://")
                t = t.substringBefore('/').substringBefore('?')
                t = t.trim().trimEnd('.').lowercase()
                while (t.startsWith("^") || t.startsWith("*") || t.startsWith(".")) t = t.substring(1)
                if (t.isEmpty()) continue
                if (!t.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == ':' }) continue
                out.add(t)
            }
            return out.toList()
        }

        fun looksLikeIp(host: String): Boolean {
            if (host.contains(':')) return true
            val parts = host.split('.')
            if (parts.size != 4) return false
            return parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } && (p.toIntOrNull() ?: 256) <= 255 }
        }
    }
}
