package com.zapret.tv.ui

import android.content.res.ColorStateList
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.zapret.tv.BuildConfig
import com.zapret.tv.MainActivity
import com.zapret.tv.core.AppController
import com.zapret.tv.services.MaintenanceScheduler

class UpdatesScreen(activity: MainActivity) : BaseScreen(activity) {
    override val id = ScreenId.UPDATES

    private lateinit var versionTitle: TextView
    private lateinit var versionMeta: TextView
    private lateinit var checkButton: TextView
    private lateinit var summaryText: TextView
    private lateinit var listsValue: TextView
    private lateinit var strategiesValue: TextView
    private lateinit var sitesValue: TextView
    private lateinit var autoUpdateValue: TextView
    private lateinit var autoUpdateRow: LinearLayout
    private lateinit var manifestRow: LinearLayout
    private lateinit var manifestValue: TextView
    private lateinit var apkStatus: TextView
    private lateinit var apkNotes: TextView
    private lateinit var apkProgressRow: LinearLayout
    private lateinit var apkProgressBar: ProgressBar
    private lateinit var apkProgressText: TextView
    private lateinit var apkPrimary: TextView
    private lateinit var apkSecondary: TextView
    private lateinit var errorsCard: LinearLayout
    private lateinit var errorsText: TextView
    private var lastApkState: String = ""

    override fun build(): View {
        val root = baseRoot()
        root.addView(headerRow("Обновления", "Списки, стратегии, цели тестов и самообновление APK"))

        val (scroll, content) = scrollColumn()
        root.addView(scroll)

        // ------------------------------------------------------------ version card
        val verCard = flatCard(activity, 16f, 16).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        versionTitle = text(activity, "Zapret TV", 20f, Pal.TEXT, bold = true)
        versionMeta = text(activity, "", 11.5f, Pal.MUTED).apply {
            setMargins(0, activity.dp(5), 0, 0)
            setLineSpacing(0f, 1.12f)
        }
        verCard.addView(versionTitle)
        verCard.addView(versionMeta)
        content.addView(verCard)

        val checkRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = activity.dp(12) }
        }
        checkButton = button(activity, "Проверить обновления сейчас", primary = true)
        checkButton.setOnClickListener {
            if (AppController.updateChecking) AppController.toast("Проверка уже идёт…")
            else AppController.checkUpdates(manual = true)
        }
        focusPop(checkButton, 1.03f)
        checkRow.addView(checkButton)
        summaryText = text(activity, "", 12f, Pal.MUTED).apply {
            setMargins(activity.dp(14), 0, 0, 0)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.1f)
        }
        checkRow.addView(summaryText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(checkRow)

        // ------------------------------------------------------------ content status
        content.addView(sectionTitle("СОДЕРЖИМОЕ", top = 14, bottom = 6))
        val infoCard = flatCard(activity, 16f, 16)
        infoCard.addView(infoLine("Списки Flowseal", "listsValue").also { listsValue = it.second }.first)
        infoCard.addView(divider(activity, 7, 7))
        infoCard.addView(infoLine("Стратегии обхода", "strategiesValue").also { strategiesValue = it.second }.first)
        infoCard.addView(divider(activity, 7, 7))
        infoCard.addView(infoLine("Цели автотеста", "sitesValue").also { sitesValue = it.second }.first)
        content.addView(infoCard)

        autoUpdateRow = rowCard(
            "Автообновление",
            "ВКЛ",
            "Каждые 12 часов обновлять списки, стратегии, цели и проверять манифест APK (JobScheduler).",
            13f
        ) {
            val p = AppController.prefs
            p.autoUpdate = !p.autoUpdate
            MaintenanceScheduler.sync(activity)
            refresh()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = activity.dp(10) }
        }
        autoUpdateValue = ((autoUpdateRow.getChildAt(0) as LinearLayout).getChildAt(1)) as TextView
        content.addView(autoUpdateRow)

        // ------------------------------------------------------------ APK update
        content.addView(sectionTitle("САМООБНОВЛЕНИЕ APK", top = 14, bottom = 6))
        val apkCard = flatCard(activity, 16f, 16)
        apkStatus = text(activity, "", 14.5f, Pal.TEXT, bold = true).apply {
            setLineSpacing(0f, 1.1f)
        }
        apkCard.addView(apkStatus, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        apkNotes = text(activity, "", 12f, Pal.MUTED).apply {
            setMargins(0, activity.dp(6), 0, 0)
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.14f)
        }
        apkCard.addView(apkNotes, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        apkProgressRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        apkProgressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(Pal.ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(0xFF1B2C44.toInt())
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(0, activity.dp(10), 1f)
        }
        apkProgressText = text(activity, "", 12f, Pal.TEXT_DIM, bold = true, mono = true)
        apkProgressRow.addView(apkProgressBar)
        apkProgressRow.addView(apkProgressText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = activity.dp(12) })
        apkCard.addView(apkProgressRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = activity.dp(10) })

        val apkButtons = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        apkPrimary = button(activity, "Скачать APK", primary = true)
        focusPop(apkPrimary, 1.03f)
        apkSecondary = button(activity, "Удалить файл", danger = true)
        focusPop(apkSecondary, 1.03f)
        apkButtons.addView(apkPrimary)
        apkButtons.addView(apkSecondary, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = activity.dp(10) })
        apkCard.addView(apkButtons, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = activity.dp(12) })
        content.addView(apkCard)

        manifestRow = rowCard(
            "Источник обновлений APK",
            if (BuildConfig.DEBUG) "GitHub Developer Builds" else "GitHub Releases",
            if (BuildConfig.DEBUG) {
                "Тестовая версия автоматически проверяет последние Developer-сборки проекта. Стабильный релиз обновляется отдельно."
            } else {
                "Стабильная версия проверяет опубликованные GitHub Releases проекта."
            } + " Можно указать собственный JSON/API URL; очистите поле, чтобы отключить самообновление APK.",
            12f
        ) { openManifestDialog() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = activity.dp(10) }
        }
        manifestValue = ((manifestRow.getChildAt(0) as LinearLayout).getChildAt(1)) as TextView
        content.addView(manifestRow)

        errorsCard = flatCard(activity, 14f, 14).apply {
            background = rounded(Pal.RED_DIM, activity.dp(14), 0xFF6B2A38.toInt(), activity.dp(1.1f))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = activity.dp(10) }
        }
        errorsText = text(activity, "", 12f, 0xFFFFB3C0.toInt()).apply {
            setLineSpacing(0f, 1.15f)
        }
        errorsCard.addView(errorsText)
        content.addView(errorsCard)

        content.addView(text(
            activity,
            "Для установки APK разрешите Zapret TV установку неизвестных приложений (Настройки Android → Безопасность → Установка неизвестных приложений). Настройки, стратегии и свои сервисы сохраняются. Проверка и загрузка идут по HTTPS: при работающем локальном SOCKS используется он, иначе — прямое соединение. Установку вы подтверждаете сами.",
            11.5f, Pal.DIM
        ).apply {
            setMargins(activity.dp(4), activity.dp(12), activity.dp(4), activity.dp(8))
            setLineSpacing(0f, 1.15f)
        })

        refresh()
        return root
    }

    private fun infoLine(label: String, initial: String): Pair<View, TextView> {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
        }
        val l = text(activity, label, 13f, Pal.MUTED)
        row.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val v = text(activity, initial, 12f, Pal.TEXT_DIM, bold = true, mono = true).apply {
            gravity = Gravity.END
            maxLines = 2
        }
        row.addView(v, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        return Pair(row, v)
    }

    private fun openManifestDialog() {
        val prefs = AppController.prefs
        showInputDialog(
            activity,
            "URL манифеста APK",
            "По умолчанию используется GitHub Releases проекта Zapret TV. Можно указать собственный JSON или GitHub Releases API URL. Очистите поле, чтобы отключить самообновление APK.",
            initial = prefs.apkManifestUrl,
            hint = "https://example.com/zapret-tv-update.json",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            positiveLabel = "Сохранить",
            validate = { value ->
                if (value.isNotEmpty() && !value.startsWith("https://", true)) {
                    "Для обновлений APK нужна HTTPS-ссылка"
                } else null
            }
        ) { value ->
            prefs.apkManifestUrl = value
            AppController.toast(if (value.isEmpty()) "Самообновление APK выключено" else "Источник обновлений APK сохранён")
            refresh()
            manifestRow.post { manifestRow.requestFocus() }
        }
    }

    private fun formatUpdated(ts: Long): String = if (ts <= 0L) "встроенные" else timeFmt(ts)

    private fun styleAction(b: TextView, label: String, primary: Boolean, danger: Boolean) {
        b.visibility = View.VISIBLE
        b.text = label
        b.textSize = 13.5f
        b.setPadding(activity.dp(18), activity.dp(11), activity.dp(18), activity.dp(11))
        b.minHeight = activity.dp(44)
        b.minWidth = 0
        b.background = if (primary) {
            accentSelector(activity, Pal.ACCENT, radiusDp = 14f)
        } else {
            focusSelector(
                activity, Pal.CARD, Pal.CARD_FOCUS, Pal.STROKE,
                if (danger) Pal.RED else Pal.ACCENT, radiusDp = 14f
            )
        }
        b.setTextColor(textSelector(if (primary) Pal.DARK_TEXT else if (danger) Pal.RED else Pal.TEXT))
    }

    private fun hideAction(b: TextView) {
        b.visibility = View.GONE
    }

    private fun shortUrl(url: String): String {
        val clean = url.substringAfter("://").trimEnd('/')
        return if (clean.length > 42) clean.take(39) + "…" else clean
    }

    override fun requestInitialFocus() {
        checkButton.requestFocus()
    }

    override fun refresh() {
        val prefs = AppController.prefs
        val updates = AppController.updates
        val checking = AppController.updateChecking

        versionTitle.text = "Zapret TV ${BuildConfig.VERSION_NAME}"
        val shownVersionCode = if (BuildConfig.DEBUG) 100000 + BuildConfig.DEVELOPER_BUILD_NUMBER else BuildConfig.VERSION_CODE
        val channel = if (BuildConfig.DEBUG) {
            "DEVELOPER • CI #${BuildConfig.DEVELOPER_BUILD_NUMBER} • commit ${BuildConfig.BUILD_COMMIT}"
        } else {
            "STABLE • commit ${BuildConfig.BUILD_COMMIT}"
        }
        versionMeta.text = "код $shownVersionCode • $channel\n" +
                "Движок ByeDPI + hev-socks5-tunnel • ABI: arm64-v8a / armeabi-v7a / x86_64"
        checkButton.text = if (checking) "Проверка обновлений…" else "Проверить обновления сейчас"
        summaryText.text = when {
            checking -> "Проверка источников и манифеста APK…"
            AppController.updateSummary.isNotBlank() -> AppController.updateSummary
            else -> "Содержимое обновляется из Flowseal/zapret-discord-youtube, ByeDPIAndroid и вашего манифеста APK."
        }
        summaryText.setTextColor(if (AppController.updateSummary.contains("ошибк", ignoreCase = true)) Pal.AMBER else Pal.MUTED)

        listsValue.text = formatUpdated(prefs.listsUpdatedAt)
        strategiesValue.text = "${AppController.strategies.strategies.size} шт • ${formatUpdated(prefs.strategiesUpdatedAt)}"
        sitesValue.text = formatUpdated(prefs.sitesUpdatedAt)

        autoUpdateValue.text = if (prefs.autoUpdate) "ВКЛ" else "ВЫКЛ"
        autoUpdateValue.setTextColor(if (prefs.autoUpdate) Pal.ACCENT else Pal.MUTED)

        manifestValue.text = when {
            prefs.apkManifestUrl.isBlank() -> "выключено"
            prefs.usesDefaultApkManifestUrl -> if (BuildConfig.DEBUG) {
                "GitHub Developer • по умолчанию"
            } else {
                "GitHub Releases • по умолчанию"
            }
            else -> shortUrl(prefs.apkManifestUrl)
        }
        manifestValue.setTextColor(if (prefs.apkManifestUrl.isBlank()) Pal.MUTED else Pal.ACCENT)

        errorsCard.visibility = View.GONE
        val errs = updates.lastReport?.errors.orEmpty()
        if (errs.isNotEmpty() && !checking) {
            errorsCard.visibility = View.VISIBLE
            errorsText.text = "Ошибки последней проверки:\n" + errs.joinToString("\n") { "• $it" }
        }

        // ------------------------------------------------------------ APK state
        val file = updates.apkFile
        val downloaded = file.exists() && file.length() > 100 * 1024
        val downloading = AppController.isApkDownloadActive()
        val info = updates.apkInfo

        apkProgressRow.visibility = View.GONE
        apkNotes.visibility = View.GONE
        apkNotes.text = ""
        hideAction(apkPrimary)
        hideAction(apkSecondary)

        if (downloading) {
            apkStatus.text = updates.downloadMessage.ifBlank { "Загрузка APK…" }
            apkStatus.setTextColor(Pal.BLUE)
            apkProgressRow.visibility = View.VISIBLE
            val p = updates.downloadProgress
            if (p in 0..100) {
                apkProgressBar.isIndeterminate = false
                apkProgressBar.progress = p
                apkProgressText.text = "$p%"
            } else {
                apkProgressBar.isIndeterminate = true
                apkProgressText.text = "…"
            }
            styleAction(apkPrimary, "Отменить загрузку", primary = false, danger = true)
            apkPrimary.setOnClickListener { AppController.cancelApkDownload() }
            return
        }

        if (downloaded) {
            val ver = prefs.apkReadyVersion.ifBlank { "новая версия" }
            apkStatus.text = "APK готов к установке: $ver"
            apkStatus.setTextColor(Pal.ACCENT)
            val notes = prefs.apkReadyNotes.trim()
            if (notes.isNotEmpty()) {
                apkNotes.text = notes.take(900)
                apkNotes.visibility = View.VISIBLE
            }
            styleAction(apkPrimary, "Установить обновление", primary = true, danger = false)
            apkPrimary.setOnClickListener { activity.installApkUpdate() }
            styleAction(apkSecondary, "Удалить файл", primary = false, danger = true)
            apkSecondary.setOnClickListener {
                AppController.deleteDownloadedApk()
                AppController.toast("Файл обновления удалён")
                refresh()
            }
            return
        }

        if (checking) {
            apkStatus.text = "Проверяю последнюю версию Zapret TV…"
            apkStatus.setTextColor(Pal.BLUE)
            hideAction(apkPrimary)
            return
        }

        if (info != null) {
            val err = updates.downloadError
            if (err != null) {
                apkStatus.text = "Ошибка загрузки: $err"
                apkStatus.setTextColor(Pal.RED)
            } else {
                val ver = info.versionName.ifBlank { info.versionCode.toString() }
                apkStatus.text = "Доступна версия $ver (установлена ${BuildConfig.VERSION_NAME})"
                apkStatus.setTextColor(Pal.AMBER)
            }
            val notes = info.notes.trim()
            if (notes.isNotEmpty()) {
                apkNotes.text = notes.take(900)
                apkNotes.visibility = View.VISIBLE
            }
            styleAction(
                apkPrimary,
                "Обновить сейчас",
                primary = true,
                danger = false
            )
            apkPrimary.setOnClickListener {
                AppController.checkAndInstallApkUpdate { activity.installApkUpdate() }
            }
            return
        }

        val msg = when {
            updates.apkMessage.isNotBlank() -> updates.apkMessage
            prefs.apkManifestUrl.isBlank() -> "Самообновление APK выключено: укажите источник обновлений"
            else -> "Проверьте наличие новой версии Zapret TV."
        }
        apkStatus.text = msg
        val isErr = msg.startsWith("Не удалось") || msg.startsWith("Ошибка") || msg.startsWith("В манифесте")
        apkStatus.setTextColor(if (isErr) Pal.AMBER else Pal.MUTED)
        if (prefs.apkManifestUrl.isNotBlank()) {
            styleAction(apkPrimary, "Проверить и обновить", primary = true, danger = false)
            apkPrimary.setOnClickListener {
                AppController.checkAndInstallApkUpdate { activity.installApkUpdate() }
            }
        }
    }
}
