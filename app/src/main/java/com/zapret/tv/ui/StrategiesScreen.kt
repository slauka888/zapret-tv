package com.zapret.tv.ui

import android.content.res.ColorStateList
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.zapret.tv.MainActivity
import com.zapret.tv.core.AppController
import com.zapret.tv.data.Strategy
import com.zapret.tv.data.StrategyResult

class StrategiesScreen(activity: MainActivity) : BaseScreen(activity) {
    override val id = ScreenId.STRATEGIES

    private class Row(
        val id: String,
        val root: LinearLayout,
        val result: TextView,
        val enabled: TextView,
        val selected: TextView,
        var key: String = ""
    )

    private lateinit var subtitleView: TextView
    private lateinit var testStatus: TextView
    private lateinit var testDetail: TextView
    private lateinit var bestLine: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var testButton: TextView
    private lateinit var listContainer: LinearLayout
    private var listSignature = ""
    private val rows = LinkedHashMap<String, Row>()
    private var firstFocusRowId: String? = null

    override fun build(): View {
        val root = baseRoot()
        val header = headerRow("Стратегии обхода", "…")
        subtitleView = (header.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        root.addView(header)

        // ------------------------------------------------------------ test panel
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(18), activity.dp(14), activity.dp(18), activity.dp(14))
            background = rounded(Pal.CARD, activity.dp(18), 0xFF1F5C52.toInt(), activity.dp(1.4f))
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = activity.dp(12) }
        }
        root.addView(panel)

        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
        }
        titleCol.addView(text(activity, "АВТОТЕСТ СТРАТЕГИЙ", 11.5f, Pal.ACCENT, bold = true).apply {
            letterSpacing = 0.09f
        })
        testStatus = text(activity, "", 16.5f, Pal.TEXT, bold = true).apply {
            setMargins(0, activity.dp(4), 0, 0)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(testStatus, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        topRow.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        testButton = button(activity, "Запустить автотест", primary = true)
        testButton.setOnClickListener {
            if (AppController.testing) AppController.cancelAutoTest()
            else AppController.startAutoTest()
        }
        focusPop(testButton, 1.03f)
        topRow.addView(testButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = activity.dp(16) })
        panel.addView(topRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val progRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(Pal.ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(0xFF1B2C44.toInt())
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(0, activity.dp(10), 1f)
        }
        progressText = text(activity, "", 12f, Pal.TEXT_DIM, bold = true, mono = true)
        progRow.addView(progressBar)
        progRow.addView(progressText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = activity.dp(12) })
        panel.addView(progRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = activity.dp(10) })

        testDetail = text(activity, "", 12.5f, Pal.TEXT_DIM).apply {
            setMargins(0, activity.dp(9), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.1f)
        }
        panel.addView(testDetail, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        bestLine = text(activity, "", 12f, Pal.ACCENT, bold = true).apply {
            setMargins(0, activity.dp(5), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        panel.addView(bestLine, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // ------------------------------------------------------------ strategy list
        val scroll = ScrollView(activity).apply {
            isFocusable = false
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        listContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
            setPadding(0, activity.dp(2), 0, activity.dp(12))
        }
        scroll.addView(listContainer, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(scroll)

        refresh()
        return root
    }

    private fun strategiesSignature(): String =
        AppController.strategies.strategies.joinToString("|") { it.id + ":" + it.args + ":" + it.name + ":" + AppController.strategies.isEnabled(it.id) }

    private fun ensureList() {
        val sig = strategiesSignature()
        if (sig == listSignature) return
        val focusedId = rows.values.firstOrNull { it.root.isFocused }?.id
        val wasAttached = listContainer.isAttachedToWindow
        listSignature = sig
        rows.clear()
        listContainer.removeAllViews()
        val list = AppController.strategies.strategies
        for ((idx, s) in list.withIndex()) {
            val row = buildRow(s, idx)
            rows[s.id] = row
            listContainer.addView(row.root)
        }
        firstFocusRowId = AppController.strategies.selected().id
        if (wasAttached) {
            val target = focusedId ?: firstFocusRowId
            listContainer.post {
                val r = (if (target != null) rows[target] else null)
                    ?: rows.values.firstOrNull()
                r?.root?.requestFocus()
            }
        }
    }

    private fun buildRow(s: Strategy, index: Int): Row {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(16), activity.dp(11), activity.dp(15), activity.dp(11))
            isFocusable = true
            isClickable = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            background = cardSelector(activity, 15f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = activity.dp(8) }
        }
        focusPop(root, 1.01f)

        val left = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
        }
        val num = String.format(java.util.Locale.US, "%02d", index + 1)
        left.addView(text(activity, "$num. ${s.name}", 15.5f, Pal.TEXT, bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        left.addView(text(activity, s.args, 11f, Pal.DIM, mono = true).apply {
            setMargins(0, activity.dp(4), 0, 0)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val right = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            isFocusable = false
        }
        val result = text(activity, "не проверена", 11.5f, Pal.DIM, bold = true, mono = true).apply {
            setPadding(activity.dp(10), activity.dp(5), activity.dp(10), activity.dp(5))
            background = rounded(Pal.CARD_SOFT, activity.dp(20), Pal.STROKE, activity.dp(1f))
            isSingleLine = true
        }
        right.addView(result)
        val enabled = text(activity, "ВКЛ", 9.5f, Pal.DARK_TEXT, bold = true).apply {
            letterSpacing = 0.08f
            setPadding(activity.dp(9), activity.dp(4), activity.dp(9), activity.dp(4))
            background = rounded(Pal.ACCENT, activity.dp(20))
            setMargins(0, activity.dp(5), 0, 0)
        }
        right.addView(enabled)
        val selected = text(activity, "ВЫБРАНА", 9.5f, Pal.DARK_TEXT, bold = true).apply {
            letterSpacing = 0.08f
            setPadding(activity.dp(9), activity.dp(4), activity.dp(9), activity.dp(4))
            background = rounded(Pal.ACCENT, activity.dp(20))
            visibility = View.GONE
            setMargins(0, activity.dp(5), 0, 0)
        }
        right.addView(selected)
        root.addView(right, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = activity.dp(12) })

        root.setOnClickListener {
            AppController.selectStrategy(s.id)
            refresh()
        }
        enabled.setOnClickListener {
            AppController.strategies.toggleEnabled(s.id)
            refresh()
        }
        return Row(s.id, root, result, enabled, selected)
    }

    private fun updateRow(row: Row, s: Strategy, selectedId: String, result: StrategyResult?) {
        val selected = s.id == selectedId
        val isEnabled = AppController.strategies.isEnabled(s.id)
        val enabledKey = if (isEnabled) "ВКЛ" else "ВЫКЛ"
        if (row.enabled.text.toString() != enabledKey) {
            row.enabled.text = enabledKey
            if (isEnabled) {
                row.enabled.setTextColor(Pal.DARK_TEXT)
                row.enabled.background = rounded(Pal.ACCENT, activity.dp(20))
            } else {
                row.enabled.setTextColor(Pal.MUTED)
                row.enabled.background = rounded(Pal.CARD_SOFT, activity.dp(20), Pal.STROKE, activity.dp(1f))
            }
        }
        val key = "$selected|${result?.passed}|${result?.total}|${result?.avgMs}|${result?.updatedAt}"
        if (key == row.key) return
        row.key = key

        if (result != null && result.total > 0) {
            if (result.passed > 0) {
                row.result.text = "${result.passed}/${result.total} • ${result.avgMs} мс"
                row.result.setTextColor(if (result.passed == result.total) Pal.ACCENT else 0xFF9BE8CB.toInt())
                row.result.background = rounded(
                    0xFF10352D.toInt(), activity.dp(20),
                    if (result.passed == result.total) 0xFF1F6B5C.toInt() else 0xFF1B594C.toInt(),
                    activity.dp(1f)
                )
            } else {
                row.result.text = "0/${result.total} • мимо"
                row.result.setTextColor(Pal.RED)
                row.result.background = rounded(Pal.RED_DIM, activity.dp(20), 0xFF6B2A38.toInt(), activity.dp(1f))
            }
        } else {
            row.result.text = "не проверена"
            row.result.setTextColor(Pal.DIM)
            row.result.background = rounded(Pal.CARD_SOFT, activity.dp(20), Pal.STROKE, activity.dp(1f))
        }
        row.selected.visibility = if (selected) View.VISIBLE else View.GONE
        row.root.background = if (selected) {
            focusSelector(
                activity, 0xFF0D2827.toInt(), Pal.CARD_FOCUS,
                0xFF1F6B5C.toInt(), Pal.ACCENT, radiusDp = 15f
            )
        } else {
            cardSelector(activity, 15f)
        }
    }

    private fun serviceBreakdown(result: StrategyResult): String =
        result.serviceResults.values.joinToString(" · ") {
            it.serviceName + " " + it.passed + "/" + it.total
        }

    private fun styleTestButton(testing: Boolean) {
        if (testing) {
            testButton.text = "Остановить автотест"
            testButton.setTextColor(textSelector(Pal.RED, Pal.TEXT))
            val normal = rounded(Pal.CARD, activity.dp(14), Pal.STROKE, activity.dp(1.5f))
            val focused = rounded(Pal.RED_DIM, activity.dp(14), Pal.RED, activity.dp(3f))
            val sl = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), focused)
                addState(intArrayOf(android.R.attr.state_pressed), focused)
                addState(intArrayOf(), normal)
            }
            testButton.background = sl
        } else {
            testButton.text = "Запустить автотест"
            testButton.setTextColor(textSelector(Pal.DARK_TEXT, Pal.DARK_TEXT))
            testButton.background = accentSelector(activity, Pal.ACCENT, radiusDp = 14f)
        }
    }

    override fun refresh() {
        val strategies = AppController.strategies
        val list = strategies.strategies
        val selectedId = strategies.selected().id
        subtitleView.text = "Профилей: ${list.size} • ${strategies.sourceLabel}"

        val testing = AppController.testing
        val progress = AppController.testProgress
        styleTestButton(testing)

        if (testing) {
            progressBar.visibility = View.VISIBLE
            progressText.visibility = View.VISIBLE
            val total = (progress?.total ?: list.size).coerceAtLeast(1)
            val index = (progress?.index ?: 0).coerceIn(0, total)
            progressBar.max = total
            progressBar.progress = index
            progressText.text = "$index / $total"
            testStatus.text = when {
                progress != null && progress.index > 0 ->
                    "Проверяется ${progress.index}/${progress.total}: ${progress.strategyName}"
                else -> "Подготовка к автотесту…"
            }
            testDetail.text = progress?.phase ?: "подготовка"
            val best = AppController.testBest
            if (best != null) {
                val bestName = list.firstOrNull { it.id == best.strategyId }?.name ?: best.strategyId
                bestLine.text = "Лучшая сейчас: $bestName • ${best.passed}/${best.total} • ${best.avgMs} мс" +
                    serviceBreakdown(best).takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
                bestLine.visibility = View.VISIBLE
            } else {
                bestLine.text = "Пока нет стратегии, прошедшей проверку"
                bestLine.visibility = View.VISIBLE
            }
        } else {
            progressBar.visibility = View.GONE
            progressText.visibility = View.GONE
            val results = strategies.results
            val testedCount = list.count { (results[it.id]?.total ?: 0) > 0 }
            testStatus.text = if (testedCount == 0) {
                "Проверим все стратегии и выберем лучшую"
            } else {
                "Проверено $testedCount из ${list.size} стратегий"
            }
            val summary = AppController.prefs.lastTestSummary.ifBlank { AppController.testSummary }
            testDetail.text = if (summary.isNotBlank()) {
                val whenText = if (AppController.prefs.lastTestAt > 0) " • ${timeFmt(AppController.prefs.lastTestAt)}" else ""
                "Последний автотест: $summary$whenText"
            } else {
                "Автотест остановит VPN, последовательно проверит каждую стратегию через локальный прокси ByeDPI по целям выбранных сервисов, выберет лучшую и снова включит VPN."
            }
            var bestId: String? = null
            var bestRes: StrategyResult? = null
            for (s in list) {
                val r = results[s.id] ?: continue
                if (r.passed > 0 && r.total > 0 && (bestRes == null || r.score > bestRes.score)) {
                    bestRes = r
                    bestId = s.id
                }
            }
            if (bestId != null && bestRes != null) {
                val bestName = list.firstOrNull { it.id == bestId }?.name ?: bestId
                bestLine.text = "Лучший результат: $bestName • ${bestRes.passed}/${bestRes.total} • ${bestRes.avgMs} мс" +
                    serviceBreakdown(bestRes).takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
                bestLine.visibility = View.VISIBLE
            } else {
                bestLine.visibility = View.GONE
            }
        }

        ensureList()
        val results = strategies.results
        for (s in list) {
            val row = rows[s.id] ?: continue
            updateRow(row, s, selectedId, results[s.id])
        }
    }

    override fun requestInitialFocus() {
        if (AppController.testing) {
            testButton.requestFocus()
            return
        }
        val target = rows[AppController.strategies.selected().id]?.root ?: rows.values.firstOrNull()?.root
        if (target != null) {
            target.requestFocus()
        } else {
            testButton.requestFocus()
        }
    }
}
