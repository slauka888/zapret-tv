package com.zapret.tv.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class StrategyRepository(private val context: Context, private val prefs: Prefs) {

    @Volatile
    var strategies: List<Strategy> = emptyList()
        private set

    @Volatile
    var sni: String = "www.google.com"
        private set

    @Volatile
    var sourceLabel: String = "встроенный набор"
        private set

    @Volatile
    var results: Map<String, StrategyResult> = emptyMap()
        private set

    /** Включены ли стратегии (id -> enabled). Хранится в prefs, восстанавливается при reload. */
    @Volatile
    var enabledStrategies: Map<String, Boolean> = emptyMap()
        private set

    private val cacheFile: File get() = File(context.filesDir, "strategies_cache.json")
    private val resultsFile: File get() = File(context.filesDir, "results.json")

    init {
        reload()
        loadResults()
    }

    @Synchronized
    fun reload() {
        // Считаем количество стратегий во встроенном наборе (без парсинга side-effects).
        val bundledCount = try {
            val text = context.assets.open("strategies.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            JSONObject(text).optJSONArray("strategies")?.length() ?: 0
        } catch (_: Exception) { 0 }
        // Кэш используем только если в нём БОЛЬШЕ стратегий, чем во встроенном.
        val cachedText = cacheFile.takeIf { it.exists() && it.length() > 0 }?.readText(Charsets.UTF_8)
        val cachedCount = cachedText?.let { try { JSONObject(it).optJSONArray("strategies")?.length() ?: 0 } catch (_: Exception) { 0 } } ?: 0
        val useCache = cachedText != null && cachedCount > bundledCount
        val loaded = if (useCache) {
            try { parseJson(cachedText!!, "обновлённый набор") } catch (_: Exception) { null }
        } else {
            try {
                val text = context.assets.open("strategies.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
                parseJson(text, "встроенный набор")!!
            } catch (_: Exception) { null }
        }
        strategies = loaded ?: listOf(
            Strategy("flowseal", "YouTube: Disorder 1 + TLSrec 3+SNI", "-d1 -r3+s -a1")
        )
        // Применить сохранённые флаги включения/выключения к только что загруженным стратегиям.
        applyEnabledFlags()
    }

    /** Включенные только стратегии (для автотеста и отображения). */
    fun enabledStrategiesList(): List<Strategy> = strategies.filter { isEnabled(it.id) }

    /** Проверка: включена ли стратегия. По умолчанию — включена. */
    fun isEnabled(id: String): Boolean = enabledStrategies[id] ?: true

    /** Переключить флаг включения стратегии и сохранить в prefs. */
    fun toggleEnabled(id: String) {
        val now = !isEnabled(id)
        val map = HashMap(enabledStrategies)
        map[id] = now
        enabledStrategies = map
        prefs.setStrategyEnabled(id, now)
        // Если выключили текущую выбранную — переключим на первую включенную.
        if (!now && strategies.any { it.id == prefs.selectedStrategy }) {
            val firstEnabled = enabledStrategiesList().firstOrNull()?.id
            if (firstEnabled != null && firstEnabled != prefs.selectedStrategy) {
                prefs.selectedStrategy = firstEnabled
            }
        }
    }

    private fun applyEnabledFlags() {
        val changed = strategies.any { s -> prefs.getStrategyEnabled(s.id) != isEnabled(s.id) }
        if (!changed) return
        val map = HashMap<String, Boolean>()
        for (s in strategies) {
            map[s.id] = prefs.getStrategyEnabled(s.id)
        }
        enabledStrategies = map
    }

    @Synchronized
    fun selected(): Strategy {
        val id = prefs.selectedStrategy
        val s = strategies.firstOrNull { it.id == id }
        if (s != null && s.enabled) return s
        // Выбранная стратегия отключена или не найдена — берём первую включенную.
        val firstEnabled = enabledStrategiesList().firstOrNull()
        if (firstEnabled != null) {
            prefs.selectedStrategy = firstEnabled.id
            return firstEnabled
        }
        // Все отключены — вернём любую (фолбэк).
        return s ?: strategies.first()
    }

    fun select(id: String) {
        prefs.selectedStrategy = id
    }

    fun resolveArgs(strategy: Strategy, port: Int, bindAddress: String = "127.0.0.1"): List<String> {
        val substituted = strategy.args.replace("{sni}", sni.ifBlank { "www.google.com" })
        val args = ArrayList<String>()
        args.add("--ip")
        args.add(bindAddress)
        args.add("--port")
        args.add(port.toString())
        args.addAll(shellSplit(substituted))
        return args
    }

    private fun parseJson(text: String, source: String): List<Strategy>? {
        val root = JSONObject(text)
        val arr: JSONArray = root.optJSONArray("strategies") ?: return null
        if (arr.length() == 0) return null
        val out = ArrayList<Strategy>()
        val ids = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val args = o.optString("args").trim()
            if (args.isEmpty()) continue
            var id = o.optString("id").trim()
            if (id.isEmpty() || ids.contains(id)) id = "s" + (i + 1).toString().padStart(2, '0')
            var n = 1
            var unique = id
            while (ids.contains(unique)) { unique = id + "-" + (++n) }
            id = unique
            ids.add(id)
            val name = o.optString("name").trim().ifEmpty { describeArgs(args) }
            out.add(Strategy(id, name, args, o.optString("note", "")))
        }
        if (out.isEmpty()) return null
        val newSni = root.optString("sni").trim().ifEmpty { "www.google.com" }
        synchronized(this) {
            sni = newSni
            sourceLabel = source
        }
        return out
    }

    private fun parseRawStrategies(text: String): List<Strategy> {
        val lines = text.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            .toList()
        if (lines.isEmpty()) return emptyList()
        val out = ArrayList<Strategy>()
        out.add(Strategy("flowseal", "YouTube: Disorder 1 + TLSrec 3+SNI", "-d1 -r3+s -a1", "Базовый пресет в духе Flowseal"))
        out.add(Strategy("flowseal-split", "YouTube: Split 1 + TLSrec 3+SNI", "-s1 -r3+s -a1", "Мягкий сплит, помогает при простом DPI"))
        out.add(Strategy("flowseal-disorder-tls", "YouTube: Disorder 1 + TLSrec 5+SNI + FakeSNI", "-d1 -r5+s -f-1 -n {sni} -Qr -a1", "Disorder + подмена SNI в фейковом пакете"))
        out.add(Strategy("byedpi-default", "ByeDPI: OOB 1 + TLSrec -5", "-o1 -a1 -r-5+se", "Команда по умолчанию из ByeDPIAndroid"))
        for ((idx, line) in lines.withIndex()) {
            out.add(Strategy("s%02d".format(idx + 1), "%02d. %s".format(idx + 1, describeArgs(line)), line))
        }
        return out
    }

    /**
     * Parse downloaded strategies (our JSON format or a raw ByeDPIAndroid
     * proxytest_strategies.list). Returns the number of strategies or 0 if the
     * content was invalid.
     */
    @Synchronized
    fun updateFromContent(text: String, updatedAt: Long): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0
        val parsed: List<Strategy>
        val normalized: String
        if (trimmed.startsWith("{")) {
            val list = try { parseJson(trimmed, "обновлённый набор") } catch (_: Exception) { null } ?: return 0
            parsed = list
            val obj = JSONObject()
            obj.put("version", 1)
            obj.put("updated", java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(updatedAt)))
            obj.put("sni", sni)
            val arr = JSONArray()
            for (s in parsed) {
                arr.put(JSONObject().apply {
                    put("id", s.id); put("name", s.name); put("args", s.args)
                    if (s.note.isNotBlank()) put("note", s.note)
                })
            }
            obj.put("strategies", arr)
            normalized = obj.toString(2)
        } else {
            parsed = parseRawStrategies(trimmed)
            if (parsed.size < 4) return 0
            sni = "www.google.com"
            val obj = JSONObject()
            obj.put("version", 1)
            obj.put("updated", java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(updatedAt)))
            obj.put("sni", sni)
            val arr = JSONArray()
            for (s in parsed) {
                arr.put(JSONObject().apply { put("id", s.id); put("name", s.name); put("args", s.args) })
            }
            obj.put("strategies", arr)
            normalized = obj.toString(2)
        }
        cacheFile.writeText(normalized, Charsets.UTF_8)
        reload()
        return parsed.size
    }

    @Synchronized
    private fun loadResults() {
        try {
            if (resultsFile.exists()) {
                val root = JSONObject(resultsFile.readText(Charsets.UTF_8))
                val map = HashMap<String, StrategyResult>()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val o = root.optJSONObject(k)
                    if (o != null) map[k] = StrategyResult.fromJson(o)
                }
                results = map
            }
        } catch (_: Exception) {
            results = emptyMap()
        }
    }

    @Synchronized
    fun clearResults() {
        results = emptyMap()
        try {
            if (resultsFile.exists()) resultsFile.delete()
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun recordResult(result: StrategyResult) {
        val map = HashMap(results)
        map[result.strategyId] = result
        results = map
        try {
            val root = JSONObject()
            for ((k, v) in map) root.put(k, v.toJson())
            resultsFile.writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    companion object {
        fun shellSplit(input: String): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var quote: Char = 0.toChar()
            var hasToken = false
            var i = 0
            while (i < input.length) {
                val c = input[i]
                when {
                    quote != 0.toChar() -> {
                        if (c == quote) quote = 0.toChar()
                        else if (c == '\\' && quote == '"' && i + 1 < input.length) {
                            i++; cur.append(input[i])
                        } else cur.append(c)
                    }
                    c == '\'' || c == '"' -> { quote = c; hasToken = true }
                    c == '\\' && i + 1 < input.length -> { i++; cur.append(input[i]); hasToken = true }
                    c.isWhitespace() -> {
                        if (hasToken || cur.isNotEmpty()) { out.add(cur.toString()); cur.setLength(0); hasToken = false }
                    }
                    else -> { cur.append(c); hasToken = true }
                }
                i++
            }
            if (hasToken || cur.isNotEmpty()) out.add(cur.toString())
            return out
        }

        private fun prettyPos(value: String): String {
            val m = Regex("^(-?\\d+(?::\\d+:\\d+)?)(?:\\+([a-z]+))?$").matchEntire(value) ?: return value
            val base = m.groupValues[1]
            val flags = m.groupValues[2]
            if (flags.isEmpty()) return base
            val extras = ArrayList<String>()
            if (flags.contains('s')) extras.add("SNI")
            if (flags.contains('h')) extras.add("Host")
            if (flags.contains('m')) extras.add("сер.")
            if (flags.contains('e')) extras.add("конец")
            if (flags.contains('n')) extras.add("0")
            return if (extras.isEmpty()) base else base + "+" + extras.joinToString("/")
        }

        /** Lightweight Russian description for raw strategy lines (e.g. updated lists). */
        fun describeArgs(argstr: String): String {
            val toks = shellSplit(argstr)
            val parts = ArrayList<String>()
            var auto = false
            var i = 0
            val withArg = "sdoqfrtnMKelOCVjIuWTL"
            while (i < toks.size) {
                val t = toks[i]
                i++
                if (t == "-A") { auto = true; continue }
                if (!t.startsWith("-") || t.length < 2) continue
                val key = t[1]
                var value = t.substring(2)
                if (value.isEmpty() && key in withArg && i < toks.size) {
                    value = toks[i]; i++
                }
                when (key) {
                    's' -> parts.add("Split " + prettyPos(value))
                    'd' -> parts.add("Disorder " + prettyPos(value))
                    'o' -> parts.add("OOB " + prettyPos(value))
                    'q' -> parts.add("DisOOB " + prettyPos(value))
                    'f' -> parts.add("Fake " + prettyPos(value))
                    'r' -> parts.add("TLSrec " + prettyPos(value))
                    'n' -> parts.add("FakeSNI")
                    'Q' -> parts.add("TLSmod " + value)
                    't' -> parts.add("TTL " + value)
                    'T' -> parts.add("Timeout " + value)
                    'W' -> parts.add("TLS-timeout " + value)
                    'M' -> parts.add("HTTP-мод")
                    'S' -> parts.add("MD5sig")
                    'm' -> parts.add("TLSminor " + value)
                    'O' -> parts.add("FakeOff " + value)
                    'K' -> parts.add("proto " + value)
                    'e' -> parts.add("OOB-байт")
                    'A' -> { auto = true }
                    'a', 'R', 'B', 'L' -> {}
                    else -> if (!t.startsWith("-A")) parts.add(t)
                }
            }
            val uniq = ArrayList<String>()
            for (p in parts) if (!uniq.contains(p)) uniq.add(p)
            val base = if (uniq.isEmpty()) "Базовый" else uniq.take(4).joinToString(" + ") + if (uniq.size > 4) " +…" else ""
            return if (auto) "$base + авто" else base
        }
    }
}
