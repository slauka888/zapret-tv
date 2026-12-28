package com.zapret.tv.ui

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.zapret.tv.MainActivity

enum class ScreenId { DASHBOARD, SERVICES, STRATEGIES, TRAFFIC, UPDATES, SETTINGS }

abstract class BaseScreen(val activity: MainActivity) {
    abstract val id: ScreenId
    abstract fun build(): View
    abstract fun refresh()
    open fun requestInitialFocus() {}
    open fun onShown() {}
    open fun onHidden() {}

    protected fun background(): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF070B14.toInt(), 0xFF0A1324.toInt(), 0xFF070D18.toInt())
        )
    }

    protected fun baseRoot(): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = background()
            setPadding(activity.dp(28), activity.dp(18), activity.dp(28), activity.dp(16))
            isFocusable = false
        }
    }

    protected fun headerRow(title: String, subtitle: String, back: Boolean = true, trailing: View? = null): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = activity.dp(10) }
        }
        if (back) {
            val b = button(activity, "‹  Назад")
            b.textSize = 14f
            b.setPadding(activity.dp(16), activity.dp(10), activity.dp(18), activity.dp(10))
            b.minHeight = activity.dp(42)
            b.setOnClickListener { activity.goBack() }
            row.addView(b, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = activity.dp(16) })
        }
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
        }
        col.addView(text(activity, title, 23f, Pal.TEXT, bold = true))
        if (subtitle.isNotBlank()) {
            col.addView(text(activity, subtitle, 12.5f, Pal.MUTED).apply {
                setMargins(0, activity.dp(3), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) row.addView(trailing)
        return row
    }

    protected fun scrollColumn(): Pair<android.widget.ScrollView, LinearLayout> {
        val scroll = android.widget.ScrollView(activity).apply {
            isFocusable = false
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
            setPadding(0, activity.dp(4), 0, activity.dp(12))
        }
        scroll.addView(content, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        return Pair(scroll, content)
    }

    protected fun sectionTitle(title: String, top: Int = 14, bottom: Int = 8): TextView {
        return text(activity, title, 13f, Pal.MUTED, bold = true).apply {
            letterSpacing = 0.08f
            setMargins(activity.dp(4), activity.dp(top), 0, activity.dp(bottom))
        }
    }

    protected fun rowCard(label: String, value: String, hint: String = "", hintSizeSp: Float = 12f, onClick: () -> Unit): LinearLayout {
        val row = card(activity, 14f, 15)
        row.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = activity.dp(9) }
        val top = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        top.addView(text(activity, label, 16.5f, Pal.TEXT, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val v = text(activity, value, 15f, Pal.ACCENT, bold = true)
        v.gravity = Gravity.END
        v.maxLines = 2
        top.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(top)
        if (hint.isNotBlank()) {
            row.addView(text(activity, hint, hintSizeSp, Pal.MUTED).apply {
                setMargins(0, activity.dp(5), 0, 0)
                setLineSpacing(0f, 1.12f)
            })
        }
        row.setOnClickListener { onClick() }
        return row
    }
}
