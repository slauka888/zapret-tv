package com.zapret.tv.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

object Pal {
    val BG = 0xFF070B14.toInt()
    val BG2 = 0xFF0A1222.toInt()
    val CARD = 0xFF101A2B.toInt()
    val CARD_FOCUS = 0xFF182B47.toInt()
    val CARD_SOFT = 0xFF0C1525.toInt()
    val STROKE = 0xFF22324D.toInt()
    val STROKE_SOFT = 0xFF1A2940.toInt()
    val ACCENT = 0xFF2EE6A6.toInt()
    val ACCENT_LIGHT = 0xFF7AF5CE.toInt()
    val ACCENT_DIM = 0xFF0F3A30.toInt()
    val BLUE = 0xFF5B93FF.toInt()
    val BLUE_DIM = 0xFF12294E.toInt()
    val AMBER = 0xFFFFB454.toInt()
    val AMBER_DIM = 0xFF3B2A12.toInt()
    val RED = 0xFFFF5C7A.toInt()
    val RED_DIM = 0xFF3A1722.toInt()
    val TEXT = 0xFFF2F6FC.toInt()
    val TEXT_DIM = 0xFFC3CFE0.toInt()
    val MUTED = 0xFF8FA1BC.toInt()
    val DIM = 0xFF5E7089.toInt()
    val DARK_TEXT = 0xFF04140F.toInt()
}

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()

fun rounded(color: Int, radiusPx: Int, strokeColor: Int = Color.TRANSPARENT, strokePx: Int = 0): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx.toFloat()
        setColor(color)
        if (strokePx > 0) setStroke(strokePx, strokeColor)
    }
}

fun focusSelector(
    ctx: Context,
    normalColor: Int,
    focusColor: Int,
    normalStroke: Int = Pal.STROKE,
    focusStroke: Int = Pal.ACCENT,
    radiusDp: Float = 16f,
    strokeDp: Float = 1.2f,
    focusStrokeDp: Float = 2.6f
): StateListDrawable {
    val r = ctx.dp(radiusDp)
    val normal = rounded(normalColor, r, normalStroke, ctx.dp(strokeDp))
    val focused = rounded(focusColor, r, focusStroke, ctx.dp(focusStrokeDp))
    val pressed = rounded(focusColor, r, focusStroke, ctx.dp(focusStrokeDp))
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), focused)
        addState(intArrayOf(android.R.attr.state_pressed), pressed)
        addState(StateSet.WILD_CARD, normal)
    }
}

private object StateSet {
    val WILD_CARD = intArrayOf()
}

fun textSelector(normal: Int, focused: Int = Color.WHITE): ColorStateList {
    return ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_pressed), intArrayOf()),
        intArrayOf(focused, focused, normal)
    )
}

fun text(
    ctx: Context,
    value: CharSequence,
    sizeSp: Float,
    color: Int = Pal.TEXT,
    bold: Boolean = false,
    mono: Boolean = false
): TextView {
    return TextView(ctx).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        if (mono) {
            typeface = Typeface.create("monospace", if (bold) Typeface.BOLD else Typeface.NORMAL)
        } else if (bold) {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        } else {
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        setLineSpacing(0f, 1.08f)
    }
}

fun View.setMargins(left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0) {
    val lp = layoutParams
    if (lp is ViewGroup.MarginLayoutParams) {
        lp.setMargins(left, top, right, bottom)
        layoutParams = lp
    } else if (lp != null) {
        layoutParams = (lp as? ViewGroup.LayoutParams)?.let {
            ViewGroup.MarginLayoutParams(it.width, it.height).apply { setMargins(left, top, right, bottom) }
        }
    }
}

fun View.setLP(width: Int, height: Int, weight: Float = 0f) {
    layoutParams = LinearLayout.LayoutParams(width, height, weight)
}

fun View.setMarginsKeep(width: Int, height: Int, weight: Float, left: Int, top: Int, right: Int, bottom: Int) {
    layoutParams = LinearLayout.LayoutParams(width, height, weight).apply {
        setMargins(left, top, right, bottom)
    }
}

fun View.visible(show: Boolean) {
    visibility = if (show) View.VISIBLE else View.GONE
}

/** Standard focusable card / button background. */
fun cardSelector(ctx: Context, radiusDp: Float = 16f): StateListDrawable =
    focusSelector(ctx, Pal.CARD, Pal.CARD_FOCUS, Pal.STROKE, Pal.ACCENT, radiusDp = radiusDp)

/** Accent-filled primary button background. */
fun accentSelector(ctx: Context, base: Int = Pal.ACCENT, radiusDp: Float = 16f, danger: Boolean = false): StateListDrawable {
    val focusFill = if (danger) 0xFFFF7C94.toInt() else 0xFF62F3C4.toInt()
    val normal = rounded(base, ctx.dp(radiusDp), base, ctx.dp(1.5f))
    val focused = rounded(focusFill, ctx.dp(radiusDp), Color.WHITE, ctx.dp(3f))
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), focused)
        addState(intArrayOf(android.R.attr.state_pressed), focused)
        addState(intArrayOf(), normal)
    }
}

fun card(ctx: Context, radiusDp: Float = 16f, paddingDp: Int = 18): LinearLayout {
    return LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(paddingDp), ctx.dp(paddingDp), ctx.dp(paddingDp), ctx.dp(paddingDp))
        background = cardSelector(ctx, radiusDp)
        isFocusable = true
        isClickable = true
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
}

fun flatCard(ctx: Context, radiusDp: Float = 16f, paddingDp: Int = 18): LinearLayout {
    return LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(paddingDp), ctx.dp(paddingDp), ctx.dp(paddingDp), ctx.dp(paddingDp))
        background = rounded(Pal.CARD, ctx.dp(radiusDp), Pal.STROKE_SOFT, ctx.dp(1.1f))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
}

fun pill(ctx: Context, label: String, fill: Int, textColor: Int, stroke: Int = fill): TextView {
    return text(ctx, label, 12.5f, textColor, bold = true).apply {
        setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
        background = rounded(fill, ctx.dp(30), stroke, ctx.dp(1.2f))
        letterSpacing = 0.06f
        isSingleLine = true
    }
}

fun button(ctx: Context, label: String, primary: Boolean = false, danger: Boolean = false, onDark: Boolean = false): TextView {
    val tv = text(ctx, label, 15.5f, if (primary) Pal.DARK_TEXT else Pal.TEXT, bold = true)
    tv.gravity = Gravity.CENTER
    tv.setPadding(ctx.dp(22), ctx.dp(13), ctx.dp(22), ctx.dp(13))
    tv.minHeight = ctx.dp(48)
    tv.isSingleLine = true
    tv.ellipsize = TextUtils.TruncateAt.END
    tv.isFocusable = true
    tv.isClickable = true
    tv.background = if (primary) {
        accentSelector(ctx, if (danger) Pal.RED else Pal.ACCENT, radiusDp = 14f, danger = danger)
    } else {
        focusSelector(ctx, if (onDark) Pal.CARD_SOFT else Pal.CARD, Pal.CARD_FOCUS, Pal.STROKE, if (danger) Pal.RED else Pal.ACCENT, radiusDp = 14f)
    }
    tv.setTextColor(textSelector(if (primary) Pal.DARK_TEXT else if (danger) Pal.RED else Pal.TEXT))
    return tv
}

fun divider(ctx: Context, topDp: Int = 8, bottomDp: Int = 8): View {
    return View(ctx).apply {
        setBackgroundColor(Pal.STROKE_SOFT)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(1)).apply {
            setMargins(0, ctx.dp(topDp), 0, ctx.dp(bottomDp))
        }
    }
}

fun focusPop(view: View, scale: Float = 1.02f) {
    val old = view.onFocusChangeListener
    view.setOnFocusChangeListener { v, hasFocus ->
        old?.onFocusChange(v, hasFocus)
        v.animate().cancel()
        v.animate().scaleX(if (hasFocus) scale else 1f).scaleY(if (hasFocus) scale else 1f)
            .setDuration(90).start()
    }
}

fun bytesFmt(v: Long): String {
    if (v < 1024) return "$v Б"
    if (v < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f КБ", v / 1024.0)
    if (v < 1024L * 1024 * 1024) return String.format(java.util.Locale.US, "%.1f МБ", v / 1048576.0)
    return String.format(java.util.Locale.US, "%.2f ГБ", v / 1073741824.0)
}

fun timeFmt(ts: Long): String {
    if (ts <= 0) return "—"
    return java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ts))
}

fun shortTimeFmt(ts: Long): String {
    if (ts <= 0) return ""
    val now = System.currentTimeMillis()
    return if (now - ts < 24 * 3600 * 1000L) {
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(ts))
    } else {
        java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ts))
    }
}
