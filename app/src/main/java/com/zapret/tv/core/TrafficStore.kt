package com.zapret.tv.core

import com.zapret.tv.data.ConnInfo
import com.zapret.tv.data.TrafficStats
import org.json.JSONObject

/**
 * Thread-safe in-memory connection log fed by native ByeDPI telemetry
 * (newline-delimited JSON events read from a pipe).
 */
class TrafficStore {
    private data class Entry(
        var id: Long,
        var ip: String = "",
        var port: Int = 0,
        var proto: String = "tcp",
        var startedTs: Long = 0L,
        var host: String = "",
        var up: Long = 0L,
        var down: Long = 0L,
        var phase: String = "CONNECTING",
        var finalState: String = "",
        var detectMask: Int = 0,
        var error: String = "",
        var durMs: Long = 0L
    )

    private val lock = Any()
    private val entries = LinkedHashMap<Long, Entry>()
    private var totalStarted = 0
    private var okCount = 0
    private var bypassCount = 0
    private var blockedCount = 0
    private var failedCount = 0

    /** Set by AppController; maps host/ip to a human service name. */
    @Volatile
    var tagResolver: ((String, String) -> String)? = null

    fun reset() {
        synchronized(lock) {
            entries.clear()
            totalStarted = 0
            okCount = 0
            bypassCount = 0
            blockedCount = 0
            failedCount = 0
        }
    }

    fun onEvent(o: JSONObject) {
        val type = o.optString("t")
        val id = o.optLong("id", 0L)
        if (id == 0L) return
        synchronized(lock) {
            when (type) {
                "n" -> {
                    if (!entries.containsKey(id)) {
                        if (entries.size >= MAX_ENTRIES) pruneOldest()
                        entries[id] = Entry(
                            id = id,
                            ip = o.optString("ip"),
                            port = o.optInt("port"),
                            proto = o.optString("proto", "tcp"),
                            startedTs = o.optLong("ts", System.currentTimeMillis())
                        )
                        totalStarted++
                    } else {
                        val e = entries[id]!!
                        e.ip = o.optString("ip", e.ip)
                        e.port = o.optInt("port", e.port)
                    }
                }
                "h" -> {
                    val e = entries.getOrPut(id) { Entry(id) }
                    val h = o.optString("host")
                    if (h.isNotEmpty()) e.host = h
                }
                "d" -> {
                    val e = entries.getOrPut(id) { Entry(id) }
                    e.detectMask = e.detectMask or o.optInt("r")
                }
                "s" -> {
                    val e = entries.getOrPut(id) { Entry(id) }
                    if (o.optString("st") == "open") {
                        e.phase = "OPEN"
                        e.error = ""
                    } else {
                        e.phase = "FAILING"
                        e.error = o.optString("err")
                    }
                }
                "x" -> {
                    val e = entries.getOrPut(id) { Entry(id) }
                    if (e.phase != "CLOSED") {
                        e.up = o.optLong("up", e.up)
                        e.down = o.optLong("down", e.down)
                        e.durMs = o.optLong("dur", 0L)
                        val st = o.optString("st")
                        val detect = e.detectMask != 0
                        e.finalState = when {
                            st == "ok" && detect -> "bypass"
                            st == "ok" -> "ok"
                            detect -> "blocked"
                            st == "failed" -> "failed"
                            else -> "aborted"
                        }
                        e.phase = "CLOSED"
                        when (e.finalState) {
                            "ok" -> okCount++
                            "bypass" -> bypassCount++
                            "blocked" -> blockedCount++
                            else -> failedCount++
                        }
                    }
                }
            }
        }
    }

    private fun pruneOldest() {
        val it = entries.values.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.phase == "CLOSED") {
                it.remove()
                return
            }
        }
        // All active: drop the oldest anyway to keep memory bounded.
        val first = entries.keys.firstOrNull()
        if (first != null) entries.remove(first)
    }

    /** Called after the proxy stopped if some connections never got a close event. */
    fun finishActive() {
        synchronized(lock) {
            for (e in entries.values) {
                if (e.phase != "CLOSED") {
                    e.phase = "CLOSED"
                    e.finalState = if (e.detectMask != 0) "blocked" else "aborted"
                    if (e.finalState == "blocked") blockedCount++ else failedCount++
                }
            }
        }
    }

    fun stats(): TrafficStats = synchronized(lock) {
        TrafficStats(
            totalStarted = totalStarted,
            active = entries.values.count { it.phase != "CLOSED" },
            ok = okCount,
            bypass = bypassCount,
            blocked = blockedCount,
            failed = failedCount
        )
    }

    fun snapshot(limit: Int = 80): List<ConnInfo> = synchronized(lock) {
        val resolver = tagResolver
        entries.values.asSequence()
            .sortedByDescending { it.id }
            .take(limit)
            .map { e ->
                ConnInfo(
                    id = e.id, ip = e.ip, port = e.port, proto = e.proto,
                    startedTs = e.startedTs, host = e.host, up = e.up, down = e.down,
                    phase = e.phase, finalState = e.finalState, detectMask = e.detectMask,
                    error = e.error, durMs = e.durMs,
                    tag = resolver?.invoke(e.host, e.ip) ?: "Другое"
                )
            }.toList()
    }

    companion object {
        private const val MAX_ENTRIES = 400
    }
}
