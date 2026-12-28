package com.zapret.tv.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.zapret.tv.data.CustomService
import com.zapret.tv.data.ServiceRepository

data class ChoiceItem(val value: String, val label: String, val hint: String = "")

private var activeDialog: Dialog? = null

fun isDialogActive(): Boolean = activeDialog?.isShowing == true

fun dismissActiveDialog() {
    try { activeDialog?.dismiss() } catch (_: Exception) {}
    activeDialog = null
}

private class DialogShell(val dialog: Dialog, val root: LinearLayout)

private fun buildShell(activity: Activity, title: String, message: String = ""): DialogShell {
    val dialog = Dialog(activity)
    dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(activity.dp(26), activity.dp(22), activity.dp(26), activity.dp(20))
        background = rounded(Pal.CARD, activity.dp(20), Pal.STROKE, activity.dp(1.4f))
        isFocusable = false
    }
    root.addView(text(activity, title, 20f, Pal.TEXT, bold = true).apply {
        setLineSpacing(0f, 1.05f)
    })
    if (message.isNotBlank()) {
        val msg = text(activity, message, 13.5f, Pal.TEXT_DIM).apply {
            setMargins(0, activity.dp(10), 0, 0)
            setLineSpacing(0f, 1.16f)
        }
        root.addView(msg, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }
    dialog.setContentView(root)
    dialog.window?.let { w ->
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        w.setDimAmount(0.74f)
    }
    return DialogShell(dialog, root)
}

private fun present(
    activity: Activity,
    dialog: Dialog,
    widthFraction: Float = 0.5f,
    maxWidthDp: Int = 880,
    minWidthDp: Int = 460,
    onDismiss: (() -> Unit)? = null
): Dialog {
    try { activeDialog?.dismiss() } catch (_: Exception) {}
    activeDialog = dialog
    dialog.setOnDismissListener {
        if (activeDialog === dialog) activeDialog = null
        onDismiss?.invoke()
    }
    try { dialog.show() } catch (_: Exception) {}
    val dm = activity.resources.displayMetrics
    val maxW = minOf((dm.widthPixels * widthFraction).toInt(), activity.dp(maxWidthDp))
    val minW = minOf(activity.dp(minWidthDp), dm.widthPixels - activity.dp(64))
    val w = maxOf(maxW, minW).coerceAtMost(dm.widthPixels - activity.dp(48))
    dialog.window?.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
    return dialog
}

private fun dialogButtonRow(
    activity: Activity,
    negativeLabel: String?,
    onNegative: () -> Unit,
    positiveLabel: String,
    primary: Boolean,
    danger: Boolean,
    onPositive: () -> Unit
): Pair<LinearLayout, TextView> {
    val row = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        isFocusable = false
    }
    if (negativeLabel != null) {
        val neg = button(activity, negativeLabel)
        neg.setOnClickListener { onNegative() }
        row.addView(neg, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = activity.dp(12) })
    }
    val pos = button(activity, positiveLabel, primary = primary, danger = danger)
    pos.setOnClickListener { onPositive() }
    row.addView(pos, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ))
    return Pair(row, pos)
}

private fun messageDialog(
    activity: Activity,
    title: String,
    message: String,
    positive: String,
    negative: String?,
    primary: Boolean,
    danger: Boolean,
    cancelable: Boolean,
    onPositive: (() -> Unit)?,
    onNegative: (() -> Unit)?,
    onDismiss: (() -> Unit)?,
    widthFraction: Float = 0.46f,
    maxWidthDp: Int = 780
): Dialog {
    val shell = buildShell(activity, title, message)
    val d = shell.dialog
    val (row, pos) = dialogButtonRow(
        activity, negative,
        onNegative = {
            d.dismiss()
            onNegative?.invoke()
        },
        positiveLabel = positive,
        primary = primary,
        danger = danger,
        onPositive = {
            d.dismiss()
            onPositive?.invoke()
        }
    )
    shell.root.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = activity.dp(20) })
    d.setCancelable(cancelable)
    d.setCanceledOnTouchOutside(cancelable)
    d.setOnShowListener {
        shell.root.post { pos.requestFocus() }
    }
    return present(activity, d, widthFraction = widthFraction, maxWidthDp = maxWidthDp, onDismiss = onDismiss)
}

fun showMessageDialog(
    activity: Activity,
    title: String,
    message: String,
    positive: String = "Понятно",
    negative: String? = null,
    primary: Boolean = false,
    danger: Boolean = false,
    cancelable: Boolean = true,
    onPositive: (() -> Unit)? = null,
    onNegative: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null
): Dialog {
    return messageDialog(
        activity, title, message, positive, negative, primary, danger, cancelable,
        onPositive, onNegative, onDismiss
    )
}

fun showConfirmDialog(
    activity: Activity,
    title: String,
    message: String,
    confirmLabel: String = "Подтвердить",
    cancelLabel: String = "Отмена",
    danger: Boolean = false,
    onConfirm: () -> Unit
): Dialog {
    return messageDialog(
        activity, title, message, confirmLabel, cancelLabel,
        primary = true, danger = danger, cancelable = true,
        onPositive = onConfirm, onNegative = null, onDismiss = null
    )
}

fun showChoiceDialog(
    activity: Activity,
    title: String,
    message: String = "",
    options: List<ChoiceItem>,
    currentValue: String?,
    onPick: (String) -> Unit
): Dialog {
    val shell = buildShell(activity, title, message)
    val d = shell.dialog
    shell.root.addView(divider(activity, 12, 4))
    var focused: View? = null
    for (opt in options) {
        val selected = opt.value == currentValue
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(18), activity.dp(13), activity.dp(18), activity.dp(13))
            background = focusSelector(
                activity,
                if (selected) 0xFF0E2B2A.toInt() else Pal.CARD_SOFT,
                Pal.CARD_FOCUS,
                if (selected) 0xFF1F6B5C.toInt() else Pal.STROKE,
                Pal.ACCENT,
                radiusDp = 13f
            )
            isFocusable = true
            isClickable = true
        }
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
        }
        col.addView(text(activity, opt.label, 15.5f, Pal.TEXT, bold = true))
        if (opt.hint.isNotBlank()) {
            col.addView(text(activity, opt.hint, 12f, Pal.MUTED).apply {
                setMargins(0, activity.dp(3), 0, 0)
            })
        }
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (selected) {
            row.addView(pill(activity, "✓ ВЫБРАНО", Pal.ACCENT_DIM, Pal.ACCENT, Pal.ACCENT))
        }
        row.setOnClickListener {
            d.dismiss()
            onPick(opt.value)
        }
        shell.root.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = activity.dp(9) })
        if (selected && focused == null) focused = row
    }
    val cancel = button(activity, "Закрыть")
    cancel.setOnClickListener { d.dismiss() }
    shell.root.addView(cancel, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        topMargin = activity.dp(8)
        gravity = Gravity.END
    })
    if (focused == null) focused = cancel
    val first = focused
    d.setOnShowListener {
        shell.root.post { first?.requestFocus() }
    }
    return present(activity, d, widthFraction = 0.5f, maxWidthDp = 800, minWidthDp = 520)
}

private fun buildEditText(
    activity: Activity,
    initial: String,
    hintText: String,
    multiline: Boolean,
    inputTypeFlags: Int?
): EditText {
    val edit = EditText(activity).apply {
        setText(initial)
        if (initial.isNotEmpty()) setSelection(initial.length)
        hint = hintText
        textSize = 16f
        setTextColor(Pal.TEXT)
        setHintTextColor(Pal.DIM)
        includeFontPadding = true
        setPadding(activity.dp(16), activity.dp(13), activity.dp(16), activity.dp(13))
        background = focusSelector(
            activity, Pal.CARD_SOFT, Pal.CARD_FOCUS, Pal.STROKE, Pal.ACCENT,
            radiusDp = 13f, strokeDp = 1.3f, focusStrokeDp = 2.4f
        )
        isFocusable = true
        isFocusableInTouchMode = true
        if (multiline) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            isSingleLine = false
        } else {
            inputType = inputTypeFlags ?: (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            isSingleLine = true
            maxLines = 1
            setHorizontallyScrolling(true)
        }
    }
    return edit
}

private fun attachIme(activity: Activity, dialog: Dialog, edit: EditText) {
    dialog.window?.setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
    )
    dialog.setOnShowListener {
        edit.postDelayed({
            try {
                edit.requestFocus()
                val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
            } catch (_: Exception) {
            }
        }, 120)
    }
}

fun showInputDialog(
    activity: Activity,
    title: String,
    message: String = "",
    initial: String = "",
    hint: String = "",
    multiline: Boolean = false,
    inputTypeFlags: Int? = null,
    positiveLabel: String = "Сохранить",
    negativeLabel: String? = "Отмена",
    validate: ((String) -> String?)? = null,
    onResult: (String) -> Unit
): Dialog {
    val shell = buildShell(activity, title, message)
    val d = shell.dialog
    val edit = buildEditText(activity, initial, hint, multiline, inputTypeFlags)
    shell.root.addView(edit, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = activity.dp(16) })
    val errorView = text(activity, "", 12.5f, Pal.RED, bold = true).apply {
        visibility = View.GONE
        setMargins(activity.dp(4), activity.dp(8), 0, 0)
    }
    shell.root.addView(errorView, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ))
    val saveAction = {
        val value = edit.text.toString().trim()
        val err = validate?.invoke(value)
        if (err != null) {
            errorView.text = err
            errorView.visibility = View.VISIBLE
        } else {
            d.dismiss()
            onResult(value)
        }
    }
    val (row, _) = dialogButtonRow(
        activity, negativeLabel,
        onNegative = { d.dismiss() },
        positiveLabel = positiveLabel,
        primary = true,
        danger = false,
        onPositive = { saveAction() }
    )
    shell.root.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = activity.dp(18) })
    edit.setOnClickListener {
        try {
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        } catch (_: Exception) {
        }
    }
    attachIme(activity, d, edit)
    return present(activity, d, widthFraction = 0.52f, maxWidthDp = 900, minWidthDp = 520)
}

fun showCustomServiceDialog(
    activity: Activity,
    existing: CustomService?,
    onSave: (String, List<String>) -> Unit
): Dialog {
    val shell = buildShell(
        activity,
        if (existing == null) "Свой сервис" else "Изменить сервис",
        "Укажите название и домены/IP. Они используются для целей автотеста и тегов в анализе трафика. Обход работает для всего VPN."
    )
    val d = shell.dialog
    val labelStyle = { s: String ->
        text(activity, s, 12f, Pal.MUTED, bold = true).apply { letterSpacing = 0.06f }
    }
    val nameLabel = labelStyle("НАЗВАНИЕ")
    shell.root.addView(nameLabel, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = activity.dp(16) })
    val nameEdit = buildEditText(
        activity, existing?.name ?: "", "Например: Мой сервис или Rutracker",
        multiline = false, inputTypeFlags = null
    )
    shell.root.addView(nameEdit, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = activity.dp(6) })

    val domainsLabel = labelStyle("ДОМЕНЫ И IP (ЧЕРЕЗ СТРОКУ, ЗАПЯТУЮ ИЛИ ПРОБЕЛ)")
    shell.root.addView(domainsLabel, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = activity.dp(14) })
    val domainsEdit = buildEditText(
        activity, existing?.domains?.joinToString("\n") ?: "",
        "rutracker.org, 1.2.3.4\nexample.com", multiline = true, inputTypeFlags = null
    )
    shell.root.addView(domainsEdit, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = activity.dp(6) })

    val errorView = text(activity, "", 12.5f, Pal.RED, bold = true).apply {
        visibility = View.GONE
        setMargins(activity.dp(4), activity.dp(8), 0, 0)
    }
    shell.root.addView(errorView, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ))
    val (row, _) = dialogButtonRow(
        activity, "Отмена",
        onNegative = { d.dismiss() },
        positiveLabel = "Сохранить",
        primary = true,
        danger = false,
        onPositive = {
            val name = nameEdit.text.toString().trim()
            val domains = ServiceRepository.sanitizeDomains(domainsEdit.text.toString())
            when {
                name.isEmpty() -> {
                    errorView.text = "Введите название сервиса"
                    errorView.visibility = View.VISIBLE
                    nameEdit.requestFocus()
                }
                domains.isEmpty() -> {
                    errorView.text = "Укажите хотя бы один домен или IP"
                    errorView.visibility = View.VISIBLE
                    domainsEdit.requestFocus()
                }
                else -> {
                    d.dismiss()
                    onSave(name, domains)
                }
            }
        }
    )
    shell.root.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = activity.dp(18) })
    nameEdit.setOnClickListener {
        try {
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(nameEdit, InputMethodManager.SHOW_IMPLICIT)
        } catch (_: Exception) {
        }
    }
    domainsEdit.setOnClickListener {
        try {
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(domainsEdit, InputMethodManager.SHOW_IMPLICIT)
        } catch (_: Exception) {
        }
    }
    attachIme(activity, d, nameEdit)
    return present(activity, d, widthFraction = 0.56f, maxWidthDp = 940, minWidthDp = 560)
}

internal fun ellipsizeMiddle(tv: TextView) {
    tv.ellipsize = TextUtils.TruncateAt.MIDDLE
    tv.isSingleLine = true
}
