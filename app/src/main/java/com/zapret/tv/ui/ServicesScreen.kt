package com.zapret.tv.ui

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.zapret.tv.MainActivity
import com.zapret.tv.core.AppController
import com.zapret.tv.data.CustomService
import com.zapret.tv.data.ServiceDef

class ServicesScreen(activity: MainActivity) : BaseScreen(activity) {
    override val id = ScreenId.SERVICES

    private class Holder(
        val main: LinearLayout,
        val badge: TextView,
        val meta: TextView,
        var service: ServiceDef,
        var key: String = ""
    )

    private val holders = LinkedHashMap<String, Holder>()
    private lateinit var listContainer: LinearLayout
    private var addButton: TextView? = null
    private var firstFocus: View? = null
    private var structureSig = ""

    override fun build(): View {
        val root = baseRoot()
        root.addView(headerRow("Сервисы", "Отметьте нужные • обход действует на весь трафик VPN"))

        val (scroll, content) = scrollColumn()
        root.addView(scroll)
        content.addView(text(
            activity,
            "Сервисы задают приоритет и цели автотеста стратегий, а также подписывают соединения в анализе трафика. Сам DPI-обход применяется ко всему трафику, который идёт через VPN.",
            12f, Pal.MUTED
        ).apply {
            setLineSpacing(0f, 1.14f)
            setMargins(activity.dp(4), activity.dp(2), activity.dp(4), activity.dp(4))
        })
        listContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
        }
        content.addView(listContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        refresh()
        return root
    }

    private fun structureSignature(): String {
        return AppController.services.all().joinToString("|") { s ->
            s.id + ":" + s.name + ":" + s.domains.size + ":" + s.domains.firstOrNull().orEmpty() + ":" + s.desc
        }
    }

    override fun refresh() {
        val sig = structureSignature()
        if (sig != structureSig) {
            rebuildList()
        } else {
            for (s in AppController.services.all()) {
                val h = holders[s.id] ?: continue
                h.service = s
                updateHolder(h)
            }
        }
    }

    private fun rebuildList(focusId: String? = null, fallbackFocusAdd: Boolean = false) {
        val focusedId = focusId ?: holders.values.firstOrNull { it.main.isFocused }?.service?.id
        val wasAttached = listContainer.isAttachedToWindow
        structureSig = structureSignature()

        listContainer.removeAllViews()
        holders.clear()
        val all = AppController.services.all()
        val builtins = all.filter { it.builtin }
        val customs = all.filter { !it.builtin }

        listContainer.addView(sectionTitle("ВСТРОЕННЫЕ СЕРВИСЫ", top = 8, bottom = 8).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = activity.dp(8) }
        })
        for (s in builtins) addRow(s)

        listContainer.addView(sectionTitle("СВОИ СЕРВИСЫ", top = 12, bottom = 8).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = activity.dp(12) }
        })
        if (customs.isEmpty()) {
            listContainer.addView(text(
                activity,
                "Пока пусто. Добавьте свои домены или IP — они попадут в цели автотеста и в теги анализа трафика.",
                12.5f, Pal.MUTED
            ).apply {
                setLineSpacing(0f, 1.14f)
                setMargins(activity.dp(4), 0, activity.dp(4), activity.dp(10))
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        } else {
            for (s in customs) addRow(s)
        }

        val add = button(activity, "+  Добавить свой сервис", primary = true)
        add.setOnClickListener { openCustomDialog(null) }
        focusPop(add, 1.02f)
        listContainer.addView(add, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = activity.dp(8) })
        addButton = add

        firstFocus = holders["youtube"]?.main ?: holders.values.firstOrNull()?.main ?: add
        if (wasAttached) {
            val targetId = focusedId
            listContainer.post {
                val target = when {
                    targetId != null && holders.containsKey(targetId) -> holders[targetId]?.main
                    fallbackFocusAdd -> add
                    else -> firstFocus
                }
                target?.requestFocus()
            }
        }
    }

    private fun addRow(service: ServiceDef) {
        val rowWrap = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = activity.dp(9) }
        }
        val main = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(17), activity.dp(13), activity.dp(15), activity.dp(13))
            isFocusable = true
            isClickable = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            background = cardSelector(activity, 16f)
        }
        focusPop(main, 1.012f)

        val textCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
        }
        val nameRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        nameRow.addView(text(activity, service.name, 16.5f, Pal.TEXT, bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        })
        if (!service.builtin) {
            val own = text(activity, "СВОЙ", 9.5f, Pal.BLUE, bold = true, mono = true).apply {
                letterSpacing = 0.08f
                setPadding(activity.dp(8), activity.dp(3), activity.dp(8), activity.dp(3))
                background = rounded(Pal.BLUE_DIM, activity.dp(20), 0xFF2A4D8F.toInt(), activity.dp(1f))
            }
            nameRow.addView(own, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = activity.dp(9) })
        }
        textCol.addView(nameRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        textCol.addView(text(activity, service.desc, 12f, Pal.MUTED).apply {
            setMargins(0, activity.dp(4), 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val meta = text(activity, "", 11f, Pal.DIM, mono = true).apply {
            setMargins(0, activity.dp(5), 0, 0)
            isSingleLine = true
        }
        textCol.addView(meta, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val badge = pill(activity, "ВЫКЛ", Pal.CARD_SOFT, Pal.MUTED, Pal.STROKE)
        main.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        main.addView(badge, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = activity.dp(12) })

        main.setOnClickListener {
            val now = !AppController.services.isEnabled(service.id)
            AppController.services.setEnabled(service.id, now)
            val h = holders[service.id]
            if (h != null) updateHolder(h)
        }
        rowWrap.addView(main, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (!service.builtin) {
            val edit = smallButton("Изменить", danger = false) { openCustomDialog(service.id) }
            val del = smallButton("Удалить", danger = true) { confirmDelete(service.id, service.name) }
            rowWrap.addView(edit, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = activity.dp(8) })
            rowWrap.addView(del, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = activity.dp(8) })
        }
        listContainer.addView(rowWrap)
        val holder = Holder(main, badge, meta, service)
        holders[service.id] = holder
        updateHolder(holder)
    }

    private fun updateHolder(h: Holder) {
        val service = h.service
        val enabled = AppController.services.isEnabled(service.id)
        val key = enabled.toString() + "|" + service.domains.size + "|" + service.domains.hashCode() + "|" + service.id
        if (key == h.key) return
        h.key = key
        h.badge.text = if (enabled) "ВКЛ" else "ВЫКЛ"
        h.badge.setTextColor(if (enabled) Pal.ACCENT else Pal.MUTED)
        h.badge.background = rounded(
            if (enabled) Pal.ACCENT_DIM else Pal.CARD_SOFT,
            activity.dp(30),
            if (enabled) 0xFF1F6B5C.toInt() else Pal.STROKE,
            activity.dp(1.2f)
        )
        h.main.background = focusSelector(
            activity,
            if (enabled) 0xFF0D232E.toInt() else Pal.CARD_SOFT,
            Pal.CARD_FOCUS,
            if (enabled) 0xFF1F6B5C.toInt() else Pal.STROKE,
            Pal.ACCENT,
            radiusDp = 16f
        )
        val targets = AppController.services.targetCount(service)
        h.meta.text = "${service.domains.size} домен. • $targets целей для теста"
    }

    private fun smallButton(label: String, danger: Boolean, onClick: () -> Unit): TextView {
        val b = button(activity, label, danger = danger)
        b.textSize = 12.5f
        b.setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
        b.minHeight = activity.dp(44)
        b.minWidth = 0
        b.setOnClickListener { onClick() }
        return b
    }

    private fun openCustomDialog(editId: String?) {
        val existing: CustomService? = if (editId != null) {
            AppController.services.customServices().firstOrNull { it.id == editId }
        } else null
        showCustomServiceDialog(activity, existing) { name, domains ->
            if (existing == null) {
                val created = AppController.services.addCustom(name, domains)
                listContainer.post {
                    rebuildList(focusId = created.id)
                    AppController.toast("Сервис «${created.name}» добавлен и включён")
                }
            } else {
                AppController.services.updateCustom(existing.id, name, domains)
                listContainer.post {
                    rebuildList(focusId = existing.id)
                    AppController.toast("Сервис «$name» сохранён")
                }
            }
        }
    }

    private fun confirmDelete(id: String, name: String) {
        showConfirmDialog(
            activity,
            "Удалить сервис?",
            "Сервис «$name» будет удалён из списка. Обход VPN продолжит работать для всего трафика.",
            confirmLabel = "Удалить",
            danger = true
        ) {
            AppController.services.deleteCustom(id)
            listContainer.post {
                rebuildList(fallbackFocusAdd = true)
                AppController.toast("Сервис «$name» удалён")
            }
        }
    }

    override fun requestInitialFocus() {
        (firstFocus ?: addButton)?.requestFocus()
    }
}
