package com.zapret.tv.data

import org.json.JSONObject

data class Strategy(
    val id: String,
    val name: String,
    val args: String,
    val note: String = "",
    val enabled: Boolean = true
)

data class ServiceTestTargets(
    val serviceId: String,
    val serviceName: String,
    val priority: Int,
    val targets: List<String>
)

data class ServiceProbeSummary(
    val serviceName: String,
    val passed: Int,
    val total: Int,
    val avgMs: Int,
    val score: Long
)

data class StrategyResult(
    val strategyId: String,
    val passed: Int,
    val total: Int,
    val avgMs: Int,
    val score: Long,
    val updatedAt: Long,
    val serviceResults: Map<String, ServiceProbeSummary> = emptyMap(),
    val diagnosticProbeCount: Int = 0,
    val diagnosticHttpResponses: Int = 0,
    val diagnosticHttpStatusCounts: Map<Int, Int> = emptyMap()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", strategyId)
        put("passed", passed)
        put("total", total)
        put("avgMs", avgMs)
        put("score", score)
        put("updatedAt", updatedAt)
        put("cdnProbeCount", diagnosticProbeCount)
        put("cdnHttpResponses", diagnosticHttpResponses)
        put("cdnHttpStatusCounts", JSONObject().apply {
            for ((status, count) in diagnosticHttpStatusCounts) put(status.toString(), count)
        })
        put("services", JSONObject().apply {
            for ((id, summary) in serviceResults) {
                put(id, JSONObject().apply {
                    put("name", summary.serviceName)
                    put("passed", summary.passed)
                    put("total", summary.total)
                    put("avgMs", summary.avgMs)
                    put("score", summary.score)
                })
            }
        })
    }

    companion object {
        fun fromJson(o: JSONObject): StrategyResult {
            val perService = LinkedHashMap<String, ServiceProbeSummary>()
            val cdnStatuses = LinkedHashMap<Int, Int>()
            val rawCdnStatuses = o.optJSONObject("cdnHttpStatusCounts")
            if (rawCdnStatuses != null) {
                val statusKeys = rawCdnStatuses.keys()
                while (statusKeys.hasNext()) {
                    val status = statusKeys.next().toIntOrNull() ?: continue
                    cdnStatuses[status] = rawCdnStatuses.optInt(status.toString())
                }
            }
            val services = o.optJSONObject("services")
            if (services != null) {
                val keys = services.keys()
                while (keys.hasNext()) {
                    val id = keys.next()
                    val item = services.optJSONObject(id) ?: continue
                    perService[id] = ServiceProbeSummary(
                        serviceName = item.optString("name", id),
                        passed = item.optInt("passed"),
                        total = item.optInt("total"),
                        avgMs = item.optInt("avgMs"),
                        score = item.optLong("score")
                    )
                }
            }
            return StrategyResult(
                strategyId = o.optString("id"),
                passed = o.optInt("passed"),
                total = o.optInt("total"),
                avgMs = o.optInt("avgMs"),
                score = o.optLong("score"),
                updatedAt = o.optLong("updatedAt"),
                serviceResults = perService,
                diagnosticProbeCount = o.optInt("cdnProbeCount"),
                diagnosticHttpResponses = o.optInt("cdnHttpResponses"),
                diagnosticHttpStatusCounts = cdnStatuses
            )
        }
    }
}

data class ServiceDef(
    val id: String,
    val name: String,
    val desc: String,
    val domains: List<String>,
    val siteAssets: List<String> = emptyList(),
    val curatedSites: List<String> = emptyList(),
    val builtin: Boolean = true,
    val priority: Int = 50
)

data class CustomService(
    val id: String,
    val name: String,
    val domains: List<String>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("domains", org.json.JSONArray(domains))
    }

    companion object {
        fun fromJson(o: JSONObject): CustomService {
            val arr = o.optJSONArray("domains") ?: org.json.JSONArray()
            val list = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val d = arr.optString(i).trim()
                if (d.isNotEmpty()) list.add(d)
            }
            return CustomService(o.optString("id"), o.optString("name"), list)
        }
    }
}

data class ConnInfo(
    val id: Long,
    val ip: String,
    val port: Int,
    val proto: String,
    val startedTs: Long,
    val host: String,
    val up: Long,
    val down: Long,
    val phase: String,      // CONNECTING, OPEN, FAILING, CLOSED
    val finalState: String, // "", ok, bypass, blocked, failed, aborted
    val detectMask: Int,
    val error: String,
    val durMs: Long,
    val tag: String
) {
    val displayHost: String get() = if (host.isNotBlank()) host else if (ip.isNotBlank()) ip else "…"
    val isClosed: Boolean get() = phase == "CLOSED"

    /** Short state label used by the traffic analyzer. */
    fun stateLabel(): String = when {
        phase == "CLOSED" -> when (finalState) {
            "ok" -> "ОТКРЫТО"
            "bypass" -> "DPI → ОБХОД"
            "blocked" -> "БЛОКИРОВКА DPI"
            "failed" -> if (detectMask != 0) "БЛОКИРОВКА DPI" else "ОШИБКА СЕТИ"
            else -> if (detectMask != 0) "БЛОКИРОВКА DPI" else "ПРЕРВАНО"
        }
        phase == "OPEN" -> "ОТКРЫТО"
        phase == "FAILING" -> "ОШИБКА"
        detectMask != 0 -> "DPI-ТРИГГЕР…"
        else -> "ПОДКЛЮЧЕНИЕ…"
    }

    fun isProblem(): Boolean = phase == "CLOSED" &&
            (finalState == "blocked" || finalState == "failed" || finalState == "aborted")
}

data class TrafficStats(
    val totalStarted: Int,
    val active: Int,
    val ok: Int,
    val bypass: Int,
    val blocked: Int,
    val failed: Int
)

fun detectReason(mask: Int): String {
    if (mask == 0) return ""
    val parts = ArrayList<String>()
    if (mask and 8 != 0) parts.add("таймаут (похоже на DPI)")
    if (mask and 1 != 0) parts.add("подмена/редирект (DPI)")
    if (mask and 2 != 0) parts.add("обрыв TLS (DPI)")
    if (mask and 16 != 0) parts.add("обрыв соединения (DPI)")
    if (parts.isEmpty()) parts.add("DPI-детект")
    return parts.joinToString(", ")
}
