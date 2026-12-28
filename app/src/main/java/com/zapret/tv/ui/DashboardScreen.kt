package com.zapret.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.zapret.tv.MainActivity
import com.zapret.tv.core.AppController

/** Custom drawn power symbol for the main toggle card. */
private class PowerBadgeView(ctx: Context) : View(ctx) {
    var active: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val stroke = ctx.dp(3.4f).toFloat()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) / 2f - stroke * 2.4f

        if (active) {
            paint.style = Paint.Style.FILL
            paint.color = 0x262EE6A6
            canvas.drawCircle(cx, cy, r + stroke * 2.6f, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = if (active) 0xFF0E3A30.toInt() else 0xFF16253A.toInt()
        canvas.drawCircle(cx, cy, r + stroke * 1.5f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.color = if (active) Pal.ACCENT else Pal.MUTED
        rect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(rect, -52f, 284f, false, paint)
        canvas.drawLine(cx, cy - r * 0.66f, cx, cy - r * 0.02f, paint)
    }
}

class DashboardScreen(activity: MainActivity) : BaseScreen(activity) {
    override val id = ScreenId.DASHBOARD

    private class StatusStyle(val text: String, val fill: Int, val textColor: Int, val stroke: Int)

    private lateinit var statusPill: TextView
    private lateinit var modeChip: TextView
    private lateinit var powerCard: LinearLayout
    private lateinit var powerBadge: PowerBadgeView
    private lateinit var powerState: TextView
    private lateinit var powerStrategy: TextView
    private lateinit var powerArgs: TextView
    private lateinit var powerDetail: TextView
    private lateinit var powerHint: TextView
    private lateinit var smartTubeHint: TextView
    private val statValues = HashMap<String, TextView>()
    private lateinit var servicesTileDesc: TextView
    private lateinit var strategiesTileDesc: TextView
    private var lastVisualKey = ""

    override fun build(): View {
        val root = baseRoot()

        // ------------------------------------------------------------ header
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        val brandRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        brandRow.addView(text(activity, "ZAPRET", 27f, Pal.TEXT, bold = true).apply { letterSpacing = 0.05f })
        brandRow.addView(text(activity, "TV", 27f, Pal.ACCENT, bold = true).apply {
            letterSpacing = 0.05f
            setMargins(activity.dp(8), 0, 0, 0)
        })
        header.addView(brandRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        header.addView(text(activity, "DPI-обход для Android TV", 13.5f, Pal.MUTED).apply {
            setMargins(activity.dp(18), activity.dp(5), 0, 0)
            isSingleLine = true
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statusPill = pill(activity, "ВЫКЛЮЧЕН", Pal.CARD_SOFT, Pal.MUTED, Pal.STROKE)
        header.addView(statusPill)
        modeChip = pill(activity, "VPN", Pal.CARD_SOFT, Pal.TEXT_DIM, Pal.STROKE)
        header.addView(modeChip)
        root.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = activity.dp(14) })

        // ------------------------------------------------------------ main row
        val main = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(main)

        // Power card
        powerCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(24), activity.dp(22), activity.dp(24), activity.dp(20))
            isFocusable = true
            isClickable = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            background = cardSelector(activity, 20f)
        }
        powerCard.setOnClickListener { activity.toggleVpn() }
        focusPop(powerCard, 1.015f)
        main.addView(powerCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.40f))

        val powerTop = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        powerBadge = PowerBadgeView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(activity.dp(70), activity.dp(70))
        }
        powerTop.addView(powerBadge)
        val powerTitles = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
        }
        powerTitles.addView(text(activity, "DPI-ОБХОД", 12f, Pal.MUTED, bold = true).apply { letterSpacing = 0.1f })
        powerState = text(activity, "ВЫКЛЮЧЕН", 27f, Pal.TEXT, bold = true).apply {
            setMargins(0, activity.dp(3), 0, 0)
            isSingleLine = true
        }
        powerTitles.addView(powerState)
        powerTop.addView(powerTitles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = activity.dp(16)
        })
        powerCard.addView(powerTop)

        powerCard.addView(View(activity), LinearLayout.LayoutParams(1, 0, 1f))

        powerCard.addView(text(activity, "СТРАТЕГИЯ", 11.5f, Pal.MUTED, bold = true).apply { letterSpacing = 0.1f })
        powerStrategy = text(activity, "", 17f, Pal.TEXT, bold = true).apply {
            setMargins(0, activity.dp(5), 0, 0)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        powerCard.addView(powerStrategy, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        powerArgs = text(activity, "", 11.5f, Pal.DIM, mono = true).apply {
            setMargins(0, activity.dp(5), 0, 0)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        powerCard.addView(powerArgs, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // SmartTube подсказка (показывается только в режиме прокси)
        smartTubeHint = text(activity, "", 11.5f, Pal.AMBER, mono = true).apply {
            setMargins(0, activity.dp(5), 0, 0)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = android.view.View.GONE
        }
        powerCard.addView(smartTubeHint, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        powerDetail = text(activity, "", 13f, Pal.MUTED).apply {
            setMargins(0, activity.dp(12), 0, 0)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.12f)
        }
        powerCard.addView(powerDetail, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val hintRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        hintRow.addView(pill(activity, "OK / ENTER", Pal.CARD_SOFT, Pal.TEXT_DIM, Pal.STROKE))
        powerHint = text(activity, "", 12f, Pal.MUTED).apply {
            setMargins(activity.dp(10), 0, 0, 0)
            isSingleLine = true
        }
        hintRow.addView(powerHint, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        powerCard.addView(hintRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = activity.dp(14) })

        // ------------------------------------------------------------ right column
        val right = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
        }
        main.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.60f).apply {
            leftMargin = activity.dp(16)
        })

        // Stats row
        val statsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            isFocusable = false
        }
        val statDefs = listOf(
            Triple("total", "ВСЕГО", Pal.TEXT),
            Triple("active", "АКТИВНО", Pal.AMBER),
            Triple("bypass", "ОБХОД", Pal.ACCENT),
            Triple("blocked", "БЛОКИРОВКИ", Pal.RED)
        )
        for ((idx, def) in statDefs.withIndex()) {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(activity.dp(16), activity.dp(10), activity.dp(14), activity.dp(10))
                background = rounded(Pal.CARD, activity.dp(15), Pal.STROKE_SOFT, activity.dp(1.1f))
                isFocusable = false
                layoutParams = LinearLayout.LayoutParams(0, activity.dp(80), 1f).apply {
                    if (idx > 0) leftMargin = activity.dp(10)
                }
            }
            val value = text(activity, "0", 21f, def.third, bold = true, mono = true)
            card.addView(value)
            card.addView(text(activity, def.second, 10.5f, Pal.MUTED, bold = true).apply {
                letterSpacing = 0.08f
                setMargins(0, activity.dp(5), 0, 0)
                isSingleLine = true
            })
            statValues[def.first] = value
            statsRow.addView(card)
        }
        right.addView(statsRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        right.addView(text(activity, "РАЗДЕЛЫ", 12f, Pal.MUTED, bold = true).apply {
            letterSpacing = 0.1f
            setMargins(activity.dp(4), activity.dp(16), 0, activity.dp(8))
        })

        val grid = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        right.addView(grid)

        val tilesRow1 = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val tilesRow2 = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = activity.dp(10)
            }
        }
        grid.addView(tilesRow1)
        grid.addView(tilesRow2)

        fun addTile(row: LinearLayout, indexInRow: Int, badge: String, title: String, desc: String, onClick: () -> Unit): TextView {
            val tile = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(activity.dp(16), activity.dp(14), activity.dp(16), activity.dp(13))
                isFocusable = true
                isClickable = true
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                background = cardSelector(activity, 17f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (indexInRow > 0) leftMargin = activity.dp(10)
                }
            }
            focusPop(tile, 1.03f)
            tile.addView(text(activity, badge, 10f, Pal.ACCENT, bold = true, mono = true).apply {
                letterSpacing = 0.08f
                setPadding(activity.dp(9), activity.dp(4), activity.dp(9), activity.dp(4))
                background = rounded(Pal.ACCENT_DIM, activity.dp(20), 0xFF1D5A4C.toInt(), activity.dp(1f))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            tile.addView(text(activity, title, 16.5f, Pal.TEXT, bold = true).apply {
                setMargins(0, activity.dp(9), 0, 0)
                isSingleLine = true
            })
            val d = text(activity, desc, 11.5f, Pal.MUTED).apply {
                setMargins(0, activity.dp(4), 0, 0)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.08f)
            }
            tile.addView(d, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            tile.setOnClickListener { onClick() }
            row.addView(tile)
            return d
        }

        servicesTileDesc = addTile(tilesRow1, 0, "SRV", "Сервисы", "YouTube, Discord, Telegram и свои") {
            activity.navigate(ScreenId.SERVICES)
        }
        strategiesTileDesc = addTile(tilesRow1, 1, "STR", "Стратегии", "Профили обхода: вручную или автотест") {
            activity.navigate(ScreenId.STRATEGIES)
        }
        addTile(tilesRow1, 2, "AUTO", "Автотест", "Подобрать рабочую стратегию заново") {
            activity.openAutoTest()
        }
        addTile(tilesRow2, 0, "NET", "Анализ трафика", "Что открывается, а что режет DPI") {
            activity.navigate(ScreenId.TRAFFIC)
        }
        addTile(tilesRow2, 1, "UPD", "Обновления", "Списки, стратегии и самообновление") {
            activity.navigate(ScreenId.UPDATES)
        }
        addTile(tilesRow2, 2, "SET", "Настройки", "DNS, IPv6, автозапуск, источники") {
            activity.navigate(ScreenId.SETTINGS)
        }

        refresh()
        return root
    }

    override fun requestInitialFocus() {
        powerCard.requestFocus()
    }

    override fun refresh() {
        val vpnState = AppController.vpnState
        val proxyState = AppController.proxyState
        val proxyMode = AppController.prefs.proxyMode
        val testing = AppController.testing
        val progress = AppController.testProgress
        val strategy = AppController.strategies.selected()

        // Mode chip (VPN / ПРОКСИ)
        modeChip.text = if (proxyMode) "ПРОКСИ" else "VPN"
        modeChip.setTextColor(if (proxyMode) Pal.AMBER else Pal.BLUE)
        modeChip.background = rounded(if (proxyMode) 0xFF3A2E00.toInt() else 0xFF1A2A4A.toInt(), activity.dp(24), Pal.STROKE_SOFT, activity.dp(1.2f))

        // Status pill — показываем то, что сейчас активно
        val activeState = if (proxyMode) proxyState else vpnState
        val isProxyRunning = proxyMode && proxyState == AppController.ProxyState.RUNNING
        val isVpnRunning = !proxyMode && vpnState == AppController.VpnState.RUNNING
        val pill = when {
            testing -> StatusStyle("АВТОТЕСТ…", Pal.BLUE_DIM, Pal.BLUE, 0xFF2A4D8F.toInt())
            isProxyRunning -> StatusStyle("ПРОКСИ АКТИВЕН", Pal.ACCENT_DIM, Pal.ACCENT, 0xFF1F6B5C.toInt())
            isVpnRunning -> StatusStyle("VPN АКТИВЕН", Pal.ACCENT_DIM, Pal.ACCENT, 0xFF1F6B5C.toInt())
            proxyMode && proxyState == AppController.ProxyState.STARTING -> StatusStyle("ЗАПУСК…", Pal.AMBER_DIM, Pal.AMBER, 0xFF6B4A1F.toInt())
            !proxyMode && vpnState == AppController.VpnState.STARTING -> StatusStyle("ЗАПУСК…", Pal.AMBER_DIM, Pal.AMBER, 0xFF6B4A1F.toInt())
            proxyMode && proxyState == AppController.ProxyState.STOPPING -> StatusStyle("ОСТАНОВКА…", Pal.AMBER_DIM, Pal.AMBER, 0xFF6B4A1F.toInt())
            !proxyMode && vpnState == AppController.VpnState.STOPPING -> StatusStyle("ОСТАНОВКА…", Pal.AMBER_DIM, Pal.AMBER, 0xFF6B4A1F.toInt())
            else -> StatusStyle("ВЫКЛЮЧЕН", Pal.CARD_SOFT, Pal.MUTED, Pal.STROKE)
        }
        statusPill.text = pill.text
        statusPill.setTextColor(pill.textColor)
        statusPill.background = rounded(pill.fill, activity.dp(30), pill.stroke, activity.dp(1.2f))

        // Power card visual state
        val activeStateName = if (proxyMode) proxyState.name else vpnState.name
        val visualKey = activeStateName + "|" + testing + "|" + proxyMode
        if (visualKey != lastVisualKey) {
            lastVisualKey = visualKey
            powerCard.background = when {
                testing -> focusSelector(
                    activity, 0xFF0E1B33.toInt(), 0xFF16294A.toInt(), 0xFF2A4D8F.toInt(), Pal.BLUE, radiusDp = 20f
                )
                !proxyMode && vpnState == AppController.VpnState.RUNNING -> focusSelector(
                    activity, 0xFF0D2623.toInt(), 0xFF143B34.toInt(), 0xFF1E5E52.toInt(), Pal.ACCENT, radiusDp = 20f
                )
                else -> cardSelector(activity, 20f)
            }
        }
        val activeRunning = if (proxyMode) proxyState == AppController.ProxyState.RUNNING else vpnState == AppController.VpnState.RUNNING
        powerBadge.active = activeRunning && !testing

        when {
            testing -> {
                powerState.text = "ТЕСТ…"
                powerState.setTextColor(Pal.BLUE)
                powerDetail.text = if (progress != null && progress.index > 0) {
                    "Проверка ${progress.index}/${progress.total}: ${progress.strategyName}"
                } else "Подбор стратегии…"
                powerDetail.setTextColor(Pal.BLUE)
                powerHint.text = "идёт автотест — подождите"
            }
            proxyMode && proxyState == AppController.ProxyState.RUNNING -> {
                powerState.text = "ПРОКСИ ВКЛЮЧЁН"
                powerState.setTextColor(Pal.ACCENT)
                powerDetail.text = "SOCKS5-прокси на 127.0.0.1:${AppController.prefs.proxyPort} — ByeDPI без туннеля"
                powerDetail.setTextColor(Pal.MUTED)
                powerHint.text = "нажмите, чтобы выключить"
            }
            !proxyMode && vpnState == AppController.VpnState.RUNNING -> {
                powerState.text = "VPN ВКЛЮЧЁН"
                powerState.setTextColor(Pal.ACCENT)
                powerDetail.text = "Трафик идёт через локальный туннель hev-socks5 → ByeDPI"
                powerDetail.setTextColor(Pal.MUTED)
                powerHint.text = "нажмите, чтобы выключить"
            }
            proxyMode && proxyState == AppController.ProxyState.STARTING -> {
                powerState.text = "ЗАПУСК…"
                powerState.setTextColor(Pal.AMBER)
                powerDetail.text = AppController.proxyDetail.ifBlank { "Запуск SOCKS5-прокси…" }
                powerDetail.setTextColor(Pal.AMBER)
                powerHint.text = "нажмите, чтобы отменить"
            }
            !proxyMode && vpnState == AppController.VpnState.STARTING -> {
                powerState.text = "ЗАПУСК…"
                powerState.setTextColor(Pal.AMBER)
                powerDetail.text = AppController.vpnDetail.ifBlank { "Запуск VPN-туннеля…" }
                powerDetail.setTextColor(Pal.AMBER)
                powerHint.text = "нажмите, чтобы отменить"
            }
            proxyMode && proxyState == AppController.ProxyState.STOPPING -> {
                powerState.text = "ОСТАНОВКА…"
                powerState.setTextColor(Pal.AMBER)
                powerDetail.text = AppController.proxyDetail.ifBlank { "Остановка прокси…" }
                powerDetail.setTextColor(Pal.AMBER)
                powerHint.text = "подождите…"
            }
            !proxyMode && vpnState == AppController.VpnState.STOPPING -> {
                powerState.text = "ОСТАНОВКА…"
                powerState.setTextColor(Pal.AMBER)
                powerDetail.text = AppController.vpnDetail.ifBlank { "Остановка VPN…" }
                powerDetail.setTextColor(Pal.AMBER)
                powerHint.text = "подождите…"
            }
            else -> {
                powerState.text = "ВЫКЛЮЧЕН"
                powerState.setTextColor(Pal.TEXT)
                val err = if (proxyMode) AppController.proxyError else AppController.vpnError
                if (err != null) {
                    powerDetail.text = err
                    powerDetail.setTextColor(Pal.RED)
                } else {
                    powerDetail.text = if (proxyMode) {
                        "Нажмите OK, чтобы запустить локальный SOCKS5-прокси ByeDPI"
                    } else {
                        "Нажмите OK, чтобы включить DPI-обход через VPN"
                    }
                    powerDetail.setTextColor(Pal.MUTED)
                }
                powerHint.text = "включить"
            }
        }

        powerStrategy.text = strategy.name
        powerArgs.text = strategy.args

        // Stats
        val st = AppController.traffic.stats()
        statValues["total"]?.text = st.totalStarted.toString()
        statValues["active"]?.text = st.active.toString()
        statValues["bypass"]?.text = st.bypass.toString()
        statValues["blocked"]?.text = st.blocked.toString()

        // Tile descriptions
        val allServices = AppController.services.all()
        val enabled = allServices.count { AppController.services.isEnabled(it.id) }
        val custom = allServices.size - 7
        servicesTileDesc.text = buildString {
            append("Включено $enabled из ${allServices.size}")
            if (custom > 0) append(" • своих: $custom")
        }
        strategiesTileDesc.text = "Профилей: ${AppController.strategies.strategies.size} • выбран вручную или автотестом"

        // SmartTube подсказка только в режиме прокси и когда он активен
        val showSmartTubeHint = proxyMode && proxyState == AppController.ProxyState.RUNNING
        smartTubeHint.visibility = if (showSmartTubeHint) android.view.View.VISIBLE else android.view.View.GONE
        smartTubeHint.text = if (showSmartTubeHint) {
            "SmartTube: настройте SOCKS5-прокси 127.0.0.1:${AppController.prefs.proxyPort} (QUIC выключить)"
        } else ""
    }
}
