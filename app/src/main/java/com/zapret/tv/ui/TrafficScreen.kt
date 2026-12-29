package com.zapret.tv.ui

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.zapret.tv.MainActivity
import com.zapret.tv.core.AppController
import com.zapret.tv.data.ConnInfo
import com.zapret.tv.data.detectReason
import java.util.Locale

class TrafficScreen(activity: MainActivity) : BaseScreen(activity) {
    override val id = ScreenId.TRAFFIC

    private companion object {
        const val POOL = 40
    }

    private class Holder(val root: LinearLayout) {
        lateinit var host: TextView
        lateinit var sub: TextView
        lateinit var state: TextView
        lateinit var time: TextView
        lateinit var traffic: TextView
        lateinit var meta: TextView
        var boundId: Long = 0
        var boundConn: ConnInfo? = null
        var boundKey: String = ""
    }

    private val statValues = HashMap<String, TextView>()
    private val holders = ArrayList<Holder>(POOL)
    private lateinit var liveInfo: TextView
    private lateinit var emptyView: TextView
    private lateinit var strategiesButton: TextView
    private var displayedIds: List<Long> = emptyList()
    private var frozenIds: MutableList<Long>? = null

    override fun build(): View {
        val root = baseRoot()

        // Trailing buttons live in the header row.
        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            isFocusable = false
        }
        strategiesButton = button(activity, "Стратегии", primary = true)
        styleSmall(strategiesButton)
        strategiesButton.setOnClickListener { activity.navigate(ScreenId.STRATEGIES) }
        focusPop(strategiesButton, 1.03f)
        val resetButton = button(activity, "Сброс")
        styleSmall(resetButton)
        resetButton.setOnClickListener {
            AppController.traffic.reset()
            frozenIds = null
            AppController.notifyNow()
            AppController.toast("Журнал соединений очищен")
        }
        focusPop(resetButton, 1.03f)
        actions.addView(strategiesButton)
        actions.addView(resetButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = activity.dp(10) })

        root.addView(headerRow(
            "Анализ трафика",
            "Соединения через VPN в реальном времени • OK — подробности",
            trailing = actions
        ))

        // ------------------------------------------------------------ stats row
        val statsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            isFocusable = false
        }
        val defs = listOf(
            Triple("total", "ВСЕГО", Pal.TEXT),
            Triple("active", "АКТИВНО", Pal.AMBER),
            Triple("ok", "НОРМА", Pal.BLUE),
            Triple("bypass", "ОБХОД", Pal.ACCENT),
            Triple("blocked", "БЛОКИРОВКИ", Pal.RED),
            Triple("failed", "ОШИБКИ", 0xFFFF9A6C.toInt())
        )
        for ((idx, def) in defs.withIndex()) {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(activity.dp(14), activity.dp(8), activity.dp(10), activity.dp(8))
                background = rounded(Pal.CARD, activity.dp(14), Pal.STROKE_SOFT, activity.dp(1.1f))
                isFocusable = false
                layoutParams = LinearLayout.LayoutParams(0, activity.dp(66), 1f).apply {
                    if (idx > 0) leftMargin = activity.dp(9)
                }
            }
            val v = text(activity, "0", 19f, def.third, bold = true, mono = true)
            card.addView(v)
            card.addView(text(activity, def.second, 9.5f, Pal.MUTED, bold = true).apply {
                letterSpacing = 0.06f
                setMargins(0, activity.dp(4), 0, 0)
                isSingleLine = true
            })
            statValues[def.first] = v
            statsRow.addView(card)
        }
        root.addView(statsRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        liveInfo = text(activity, "", 11.5f, Pal.MUTED).apply {
            setMargins(activity.dp(4), activity.dp(9), 0, activity.dp(6))
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(liveInfo, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // ------------------------------------------------------------ list
        val scroll = ScrollView(activity).apply {
            isFocusable = false
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val listContent = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
            setPadding(0, activity.dp(2), 0, activity.dp(6))
        }
        scroll.addView(listContent, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        emptyView = text(activity, "", 14f, Pal.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(activity.dp(24), activity.dp(36), activity.dp(24), activity.dp(36))
            setLineSpacing(0f, 1.15f)
            isFocusable = false
        }
        listContent.addView(emptyView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        for (i in 0 until POOL) {
            val h = buildRow()
            holders.add(h)
            listContent.addView(h.root)
        }
        root.addView(scroll)

        refresh()
        return root
    }

    private fun styleSmall(b: TextView) {
        b.textSize = 13.5f
        b.setPadding(activity.dp(17), activity.dp(10), activity.dp(17), activity.dp(10))
        b.minHeight = activity.dp(44)
    }

    private fun buildRow(): Holder {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
            isFocusable = true
            isClickable = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            background = cardSelector(activity, 14f)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = activity.dp(7) }
        }
        val h = Holder(root)

        val hostCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
        }
        h.host = text(activity, "", 14.5f, Pal.TEXT, bold = true, mono = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        h.sub = text(activity, "", 11f, Pal.DIM).apply {
            setMargins(0, activity.dp(4), 0, 0)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        hostCol.addView(h.host, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        hostCol.addView(h.sub, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(hostCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val stateCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            isFocusable = false
        }
        h.state = text(activity, "", 11f, Pal.MUTED, bold = true).apply {
            setPadding(activity.dp(9), activity.dp(4), activity.dp(9), activity.dp(4))
            isSingleLine = true
            gravity = Gravity.CENTER
        }
        h.time = text(activity, "", 10.5f, Pal.DIM, mono = true).apply {
            setMargins(0, activity.dp(4), 0, 0)
            gravity = Gravity.END
            isSingleLine = true
        }
        stateCol.addView(h.state, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        stateCol.addView(h.time, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(stateCol, LinearLayout.LayoutParams(
            activity.dp(132), ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = activity.dp(10) })

        val trafficCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            isFocusable = false
        }
        h.traffic = text(activity, "", 11f, Pal.TEXT_DIM, bold = true, mono = true).apply {
            gravity = Gravity.END
            isSingleLine = true
        }
        h.meta = text(activity, "", 10.5f, Pal.DIM, mono = true).apply {
            setMargins(0, activity.dp(4), 0, 0)
            gravity = Gravity.END
            isSingleLine = true
        }
        trafficCol.addView(h.traffic, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        trafficCol.addView(h.meta, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(trafficCol, LinearLayout.LayoutParams(
            activity.dp(128), ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = activity.dp(10) })

        root.setOnFocusChangeListener { v, hasFocus ->
            v.animate().cancel()
            val s = if (hasFocus) 1.008f else 1f
            v.animate().scaleX(s).scaleY(s).setDuration(80).start()
            if (hasFocus) {
                if (frozenIds == null) frozenIds = ArrayList(displayedIds)
            } else {
                v.post {
                    if (holders.none { it.root.isFocused } && !isDialogActive()) {
                        if (frozenIds != null) {
                            frozenIds = null
                            refreshList()
                        }
                    }
                }
            }
        }
        root.setOnClickListener {
            val conn = h.boundConn ?: return@setOnClickListener
            showConnDetails(conn) {
                h.root.post {
                    if (h.root.isAttachedToWindow && h.root.visibility == View.VISIBLE) {
                        h.root.requestFocus()
                    }
                }
            }
        }
        return h
    }

    override fun requestInitialFocus() {
        strategiesButton.requestFocus()
    }

    private fun showConnDetails(conn: ConnInfo, onDismiss: () -> Unit) {
        val sb = StringBuilder()
        sb.append("Хост: ").append(conn.host.ifBlank { "—" }).append('\n')
        sb.append("Адрес: ").append(conn.ip).append(':').append(conn.port)
            .append(" (").append(conn.proto.uppercase(Locale.US)).append(")\n")
        sb.append("Сервис: ").append(conn.tag).append('\n')
        sb.append("Статус: ").append(conn.stateLabel()).append('\n')
        val reason = detectReason(conn.detectMask)
        if (reason.isNotBlank()) sb.append("DPI-детект: ").append(reason).append('\n')
        if (conn.error.isNotBlank()) sb.append("Ошибка: ").append(conn.error).append('\n')
        sb.append("Передано: ").append(bytesFmt(conn.up)).append(" • Принято: ").append(bytesFmt(conn.down)).append('\n')
        if (conn.durMs > 0) {
            sb.append("Длительность: ").append(String.format(Locale.US, "%.1f с", conn.durMs / 1000.0)).append('\n')
        }
        sb.append("Начало: ").append(timeFmt(conn.startedTs))
        val problem = conn.isProblem() || conn.detectMask != 0
        if (problem) {
            sb.append("\n\nСоединение выглядит проблемным. Откройте «Стратегии» и нажмите там «Запустить автотест». Приложение остановит VPN на время проверки и включит его снова после завершения.")
            showMessageDialog(
                activity, conn.displayHost, sb.toString(),
                positive = "Открыть стратегии", negative = "Закрыть",
                primary = true, onPositive = { activity.navigate(ScreenId.STRATEGIES) }, onDismiss = onDismiss
            )
        } else {
            showMessageDialog(
                activity, conn.displayHost, sb.toString(),
                positive = "Понятно", onDismiss = onDismiss
            )
        }
    }

    private fun bindRow(h: Holder, c: ConnInfo) {
        val key = listOf(
            c.id, c.host, c.ip, c.port, c.proto, c.phase, c.finalState,
            c.up, c.down, c.durMs, c.detectMask, c.error, c.tag
        ).joinToString("|")
        if (key == h.boundKey) return
        h.boundKey = key
        h.boundId = c.id
        h.boundConn = c

        h.host.text = c.displayHost
        val parts = ArrayList<String>()
        if (c.tag.isNotBlank()) parts.add(c.tag)
        if (c.host.isNotBlank() && c.ip.isNotBlank()) parts.add("${c.ip}:${c.port}")
        parts.add(c.proto.uppercase(Locale.US))
        h.sub.text = parts.joinToString(" • ")

        val label = c.stateLabel()
        h.state.text = label
        val (fg, bg, stroke) = when {
            label == "DPI → ОБХОД" -> Triple(Pal.ACCENT, Pal.ACCENT_DIM, 0xFF1F6B5C.toInt())
            label == "ОТКРЫТО" -> Triple(Pal.BLUE, Pal.BLUE_DIM, 0xFF2A4D8F.toInt())
            label == "БЛОКИРОВКА DPI" -> Triple(Pal.RED, Pal.RED_DIM, 0xFF6B2A38.toInt())
            label == "ОШИБКА" || label == "ОШИБКА СЕТИ" -> Triple(Pal.RED, Pal.RED_DIM, 0xFF6B2A38.toInt())
            label == "ПРЕРВАНО" -> Triple(Pal.MUTED, Pal.CARD_SOFT, Pal.STROKE)
            else -> Triple(Pal.AMBER, Pal.AMBER_DIM, 0xFF6B4A1F.toInt())
        }
        h.state.setTextColor(fg)
        h.state.background = rounded(bg, activity.dp(20), stroke, activity.dp(1f))
        h.time.text = shortTimeFmt(c.startedTs)

        h.traffic.text = if (c.up == 0L && c.down == 0L) "—" else "↑ ${bytesFmt(c.up)} ↓ ${bytesFmt(c.down)}"
        h.meta.text = if (c.durMs > 0) String.format(Locale.US, "%.1f с", c.durMs / 1000.0) else "порт ${c.port}"
        h.host.setTextColor(if (c.isProblem()) 0xFFFFD0D8.toInt() else Pal.TEXT)
    }

    private fun refreshList() {
        val frozen = frozenIds
        val snapshot = AppController.traffic.snapshot(if (frozen != null) 400 else POOL)
        val byId = HashMap<Long, ConnInfo>()
        for (c in snapshot) byId[c.id] = c
        val ids: List<Long> = if (frozen != null) ArrayList(frozen) else snapshot.map { it.id }
        displayedIds = ids
        var visibleCount = 0
        for (i in holders.indices) {
            val h = holders[i]
            if (i < ids.size) {
                val c = byId[ids[i]]
                if (c != null) {
                    h.root.visibility = View.VISIBLE
                    bindRow(h, c)
                    visibleCount++
                } else if (h.root.isFocused && h.boundConn != null) {
                    // Keep the focused row stable even if the entry left the store.
                    visibleCount++
                } else {
                    h.root.visibility = View.GONE
                    h.boundId = 0
                    h.boundConn = null
                    h.boundKey = ""
                }
            } else {
                h.root.visibility = View.GONE
                h.boundId = 0
                h.boundConn = null
                h.boundKey = ""
            }
        }
        emptyView.visibility = if (visibleCount == 0) View.VISIBLE else View.GONE
        if (visibleCount == 0) {
            emptyView.text = if (AppController.vpnState == AppController.VpnState.RUNNING || AppController.testing) {
                "Ожидание соединений…\nОткройте YouTube или другое приложение на телевизоре — подключения появятся здесь."
            } else {
                "VPN выключен.\nВключите DPI-обход на главном экране — здесь появится живой список соединений, и будет видно, что именно блокирует DPI."
            }
        }
    }

    override fun refresh() {
        val st = AppController.traffic.stats()
        statValues["total"]?.text = st.totalStarted.toString()
        statValues["active"]?.text = st.active.toString()
        statValues["ok"]?.text = st.ok.toString()
        statValues["bypass"]?.text = st.bypass.toString()
        statValues["blocked"]?.text = st.blocked.toString()
        statValues["failed"]?.text = (st.failed).toString()

        val state = AppController.vpnState
        val (info, color) = when {
            AppController.testing -> Pair("Идёт автотест стратегий • VPN временно остановлен", Pal.BLUE)
            state == AppController.VpnState.RUNNING -> Pair("VPN активен • журнал обновляется в реальном времени", Pal.ACCENT)
            state == AppController.VpnState.STARTING -> Pair("VPN запускается…", Pal.AMBER)
            state == AppController.VpnState.STOPPING -> Pair("VPN останавливается…", Pal.AMBER)
            else -> Pair("VPN выключен • показан последний журнал соединений", Pal.MUTED)
        }
        liveInfo.text = info
        liveInfo.setTextColor(color)

        refreshList()
    }
}
