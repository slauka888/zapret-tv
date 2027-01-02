package com.zapret.tv.ui

import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.zapret.tv.BuildConfig
import com.zapret.tv.MainActivity
import com.zapret.tv.core.AppController
import com.zapret.tv.data.UpdateManager
import com.zapret.tv.services.MaintenanceScheduler
import com.zapret.tv.services.ZapretVpnService
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.util.Enumeration

class SettingsScreen(activity: MainActivity) : BaseScreen(activity) {
    override val id = ScreenId.SETTINGS

    private lateinit var dnsValue: TextView
    private lateinit var ipv6Value: TextView
    private lateinit var autoStartValue: TextView
    private lateinit var autoUpdateValue: TextView
    private lateinit var autoTestValue: TextView
    private lateinit var timeoutValue: TextView
    private lateinit var listsUrlValue: TextView
    private lateinit var strategiesUrlValue: TextView
    private lateinit var sitesUrlValue: TextView
    private lateinit var apkUrlValue: TextView
    private lateinit var batteryValue: TextView
    private lateinit var donateRow: LinearLayout
    private lateinit var donateValue: TextView
    private lateinit var proxyValue: TextView
    private lateinit var smartTubeRow: LinearLayout
    private lateinit var smartTubeValue: TextView
    private lateinit var quicRow: LinearLayout
    private lateinit var quicValue: TextView

    private lateinit var dnsRow: LinearLayout
    private lateinit var ipv6Row: LinearLayout
    private lateinit var autoStartRow: LinearLayout
    private lateinit var autoUpdateRow: LinearLayout
    private lateinit var autoTestRow: LinearLayout
    private lateinit var timeoutRow: LinearLayout
    private lateinit var listsUrlRow: LinearLayout
    private lateinit var strategiesUrlRow: LinearLayout
    private lateinit var sitesUrlRow: LinearLayout
    private lateinit var apkUrlRow: LinearLayout
    private lateinit var batteryRow: LinearLayout
    private lateinit var resetRow: LinearLayout
    private lateinit var proxyOnlyRow: LinearLayout

    private fun valueViewOf(row: LinearLayout): TextView =
        ((row.getChildAt(0) as LinearLayout).getChildAt(1)) as TextView

    override fun build(): View {
        val root = baseRoot()
        root.addView(headerRow("Настройки", "Сеть, обслуживание, источники обновлений • v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"))
        val (scroll, content) = scrollColumn()
        root.addView(scroll)

        // ------------------------------------------------------------ network
        content.addView(sectionTitle("СЕТЬ И VPN", top = 4, bottom = 8))
        dnsRow = rowCard(
            "DNS-сервер", "",
            "Используется в VPN-туннеле. По умолчанию 1.1.1.1. Изменение перезапускает активный VPN.",
            11.5f
        ) { editDns() }
        dnsValue = valueViewOf(dnsRow)
        content.addView(dnsRow)

        ipv6Row = rowCard(
            "IPv6 в туннеле", "",
            "IPv6 всегда перехватывается VPN, чтобы не обходить фильтр. ВКЛ — передавать IPv6 через туннель; ВЫКЛ — отвечать ICMPv6 No Route и использовать IPv4.",
            11.5f
        ) {
            val p = AppController.prefs
            p.ipv6 = !p.ipv6
            applyNetworkChange()
        }
        ipv6Value = valueViewOf(ipv6Row)
        content.addView(ipv6Row)

        autoStartRow = rowCard(
            "Автозапуск при включении ТВ", "",
            "Запускать DPI-обход после загрузки Android TV (BootReceiver). Разрешение VPN должно быть уже выдано.",
            11.5f
        ) {
            val p = AppController.prefs
            p.autoStart = !p.autoStart
            AppController.toast(if (p.autoStart) "Автозапуск включён" else "Автозапуск выключен")
            refresh()
        }
        autoStartValue = valueViewOf(autoStartRow)
        content.addView(autoStartRow)

        // ------------------------------------------------------------ maintenance
        content.addView(sectionTitle("ОБСЛУЖИВАНИЕ", top = 14, bottom = 8))
        autoUpdateRow = rowCard(
            "Автообновление", "",
            "Каждые 12 часов обновлять списки Flowseal, стратегии, цели тестов и проверять манифест APK. Работает при наличии сети.",
            11.5f
        ) {
            val p = AppController.prefs
            p.autoUpdate = !p.autoUpdate
            MaintenanceScheduler.sync(activity)
            AppController.toast(if (p.autoUpdate) "Автообновление включено" else "Автообновление выключено")
            refresh()
        }
        autoUpdateValue = valueViewOf(autoUpdateRow)
        content.addView(autoUpdateRow)

        autoTestRow = rowCard(
            "Плановый автотест стратегий", "",
            "Во время планового обслуживания (каждые 12 ч) перепроверять все стратегии и выбирать лучшую. Если VPN активен, тест выполнится при следующем запуске приложения.",
            11.5f
        ) {
            val p = AppController.prefs
            p.autoTest = !p.autoTest
            MaintenanceScheduler.sync(activity)
            AppController.toast(if (p.autoTest) "Плановый автотест включён" else "Плановый автотест выключен")
            refresh()
        }
        autoTestValue = valueViewOf(autoTestRow)
        content.addView(autoTestRow)

        timeoutRow = rowCard(
            "Таймаут проверки в автотесте", "",
            "Сколько ждать ответа на одну проверяемую цель. Меньше — быстрее перебор, больше — надёжнее на медленном канале.",
            11.5f
        ) { pickTimeout() }
        timeoutValue = valueViewOf(timeoutRow)
        content.addView(timeoutRow)

        resetRow = rowCard(
            "Результаты автотеста", "сбросить",
            "Очистить накопленные оценки стратегий и сводку последнего теста. Сами стратегии и настройки останутся.",
            11.5f
        ) { confirmResetTests() }
        content.addView(resetRow)

        // Diagnostics are available only in the dedicated Developer package.
        if (BuildConfig.DEBUG && BuildConfig.APPLICATION_ID == "com.zapret.tv.debug") {
            content.addView(sectionTitle("ДИАГНОСТИКА", top = 14, bottom = 8))
            val diagnosticsRow = rowCard(
                "Отправить диагностику", "на Gmail",
                "Отправить отчёт письмом через Gmail. JSON-файл будет приложен к письму.",
                11.5f
            ) { DiagnosticsDialog.show(activity) }
            content.addView(diagnosticsRow)

            val gmailSettingsRow = rowCard(
                "Настроить Gmail", "почта и пароль приложения",
                "Указать отправителя и получателя, сохранить пароль приложения на этом телевизоре.",
                11.5f
            ) { DiagnosticsDialog.configure(activity) }
            content.addView(gmailSettingsRow)
        }

        // ------------------------------------------------------------ energy
        content.addView(sectionTitle("ЭНЕРГИЯ", top = 14, bottom = 8))
        batteryRow = rowCard(
            "Защита от убийства в фоне", "",
            "На ТВ с малым объёмом RAM система может выгружать VpnService при запуске плеера. Исключите Zapret TV из оптимизации батареи, чтобы обход не отключался при открытии YouTube.",
            11.5f
        ) { requestBatteryExemption() }
        content.addView(batteryRow)
        batteryValue = valueViewOf(batteryRow)

        // ------------------------------------------------------------ proxy-only
        content.addView(sectionTitle("РЕЖИМ РАБОТЫ", top = 14, bottom = 8))
        Log.d("ZapretTV", "SettingsScreen: built РЕЖИМ РАБОТЫ section")
        proxyOnlyRow = rowCard(
            "Режим локального прокси (без VpnService)", "",
            "Запускает ByeDPI как локальный SOCKS5-прокси на 127.0.0.1:${AppController.prefs.proxyPort} без создания VPN-туннеля. Подходит для прошивок без диалога разрешения VPN. В SmartTube укажите этот адрес как SOCKS5-прокси.",
            11.5f
        ) { toggleProxyMode() }
        content.addView(proxyOnlyRow)
        proxyValue = valueViewOf(proxyOnlyRow)

        // ------------------------------------------------------------ quic block
        content.addView(sectionTitle("БЛОКИРОВКА QUIC", top = 14, bottom = 8))
        quicRow = rowCard(
            "Блокировать QUIC/UDP 443", "",
            "Возвращает ICMP Port Unreachable на UDP 443, чтобы YouTube (Cobalt) уходил с HTTP/3 на TCP TLS 1.3, где работает обход. Без этого будет бесконечная буферизация.",
            11.5f
        ) { toggleBlockQuic() }
        content.addView(quicRow)
        quicValue = valueViewOf(quicRow)

        // ------------------------------------------------------------ smarttube
        content.addView(sectionTitle("SMARTTUBЕ", top = 14, bottom = 8))
        Log.d("ZapretTV", "SettingsScreen: built SMARTTUBЕ section")
        smartTubeRow = rowCard(
            "SmartTube — YouTube через SOCKS5",
            smartTubeProxyAddress(),
            "Укажите в SmartTube SOCKS5-прокси: " + smartTubeProxyAddress() + ". Затем нажмите, чтобы запустить SmartTube.",
            11.5f
        ) { launchSmartTube() }
        content.addView(smartTubeRow)
        smartTubeValue = valueViewOf(smartTubeRow)

        // ------------------------------------------------------------ support
        content.addView(sectionTitle("ПОДДЕРЖКА ПРОЕКТА", top = 14, bottom = 8))
        donateRow = rowCard(
            "Поддержать проект", "CloudTips",
            "Помочь развитию Zapret TV — донат через CloudTips. Ссылка откроется в браузере устройства.",
            11.5f
        ) { openDonateDialog() }
        content.addView(donateRow)
        donateValue = valueViewOf(donateRow)
        content.addView(sectionTitle("ИСТОЧНИКИ ОБНОВЛЕНИЙ", top = 14, bottom = 8))
        listsUrlRow = rowCard(
            "Списки доменов (база URL)", "",
            "По умолчанию:\n${UpdateManager.DEFAULT_LISTS_BASE}\nОжидаются файлы list-google.txt, list-general.txt, list-exclude.txt, ipset-exclude.txt. Пусто — значение по умолчанию.",
            11f
        ) { editUrl("База списков доменов", listsUrlRow, UpdateManager.DEFAULT_LISTS_BASE, isApkManifest = false) }
        listsUrlValue = valueViewOf(listsUrlRow)
        content.addView(listsUrlRow)

        strategiesUrlRow = rowCard(
            "Список стратегий (URL)", "",
            "По умолчанию:\n${UpdateManager.DEFAULT_STRATEGIES_URL}\nПодходит сырой список ByeDPIAndroid или JSON {\"sni\":\"…\",\"strategies\":[{id,name,args,note}]}. Пусто — по умолчанию.",
            11f
        ) { editUrl("URL списка стратегий", strategiesUrlRow, UpdateManager.DEFAULT_STRATEGIES_URL, isApkManifest = false) }
        strategiesUrlValue = valueViewOf(strategiesUrlRow)
        content.addView(strategiesUrlRow)

        sitesUrlRow = rowCard(
            "Цели автотеста (база URL)", "",
            "По умолчанию:\n${UpdateManager.DEFAULT_SITES_BASE}\nОжидаются proxytest_youtube.sites, proxytest_discord.sites и т.д. Пусто — встроенные наборы.",
            11f
        ) { editUrl("База целей автотеста", sitesUrlRow, UpdateManager.DEFAULT_SITES_BASE, isApkManifest = false) }
        sitesUrlValue = valueViewOf(sitesUrlRow)
        content.addView(sitesUrlRow)

        apkUrlRow = rowCard(
            "Манифест обновления APK (URL)", "",
            "JSON: {\"versionCode\":2,\"versionName\":\"1.1.0\",\"apkUrl\":\"https://…/zapret-tv.apk\",\"notes\":\"…\"} или ссылка GitHub API …/releases/latest. Пусто — самообновление APK выключено.",
            11f
        ) { editUrl("URL манифеста APK", apkUrlRow, "", isApkManifest = true) }
        apkUrlValue = valueViewOf(apkUrlRow)
        content.addView(apkUrlRow)

        // ------------------------------------------------------------ about
        content.addView(sectionTitle("О ПРИЛОЖЕНИИ", top = 14, bottom = 8))
        val about = flatCard(activity, 16f, 16).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = activity.dp(10) }
        }
        about.addView(text(
            activity,
            "Zapret TV ${BuildConfig.VERSION_NAME} (код ${BuildConfig.VERSION_CODE})",
            14f, Pal.TEXT, bold = true
        ))
        about.addView(text(
            activity,
            "Пакет: com.zapret.tv • без root • VpnService + локальный SOCKS5\n" +
                    "Движок обхода: ByeDPI (лицензия MIT) + hev-socks5-tunnel (GPL-3.0)\n" +
                    "ABI: arm64-v8a, armeabi-v7a, x86_64 • minSdk 24, targetSdk 34\n" +
                    "Списки доменов: Flowseal/zapret-discord-youtube\n" +
                    "Набор стратегий и цели тестов: ByeDPIAndroid (GPL-3.0)\n" +
                    "Архитектура VPN-туннеля вдохновлена ByeDPIAndroid",
            11.5f, Pal.MUTED
        ).apply {
            setMargins(0, activity.dp(7), 0, 0)
            setLineSpacing(0f, 1.2f)
        })
        about.addView(divider(activity, 10, 8))
        about.addView(text(
            activity,
            "Приложение не содержит рекламы и не отправляет диагностику автоматически. В Developer-сборке отчёт отправляется письмом через Gmail только после нажатия «Отправить диагностику»; Stable-сборка отправку не содержит. В отчёт не включаются IP-адреса, имя Wi-Fi и содержимое трафика. Соединения проходят через локальный туннель на устройстве.",
            11f, Pal.DIM
        ).apply { setLineSpacing(0f, 1.18f) })
        content.addView(about)

        refresh()
        return root
    }

    override fun requestInitialFocus() {
        dnsRow.requestFocus()
    }

    private fun applyNetworkChange() {
        val active = AppController.vpnState != AppController.VpnState.STOPPED
        AppController.toast(if (active) "VPN перезапускается с новыми настройками" else "Сохранено")
        AppController.restartVpnIfRunning()
        refresh()
    }

    private fun editDns() {
        val p = AppController.prefs
        showInputDialog(
            activity, "DNS-сервер",
            "IP-адрес DNS-сервера для VPN-туннеля, например 1.1.1.1 или 8.8.8.8. Можно указать IPv6-адрес.",
            initial = p.dns,
            hint = "1.1.1.1",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            validate = { value ->
                when {
                    value.isEmpty() -> "Укажите DNS-сервер"
                    value.length > 253 || !value.all { it.isLetterOrDigit() || it == '.' || it == ':' || it == '-' } ->
                        "Некорректный адрес DNS"
                    else -> null
                }
            }
        ) { value ->
            p.dns = value
            applyNetworkChange()
            dnsRow.post { dnsRow.requestFocus() }
        }
    }

    private fun pickTimeout() {
        val p = AppController.prefs
        val options = listOf(
            ChoiceItem("1500", "1500 мс", "Быстро — для стабильного канала"),
            ChoiceItem("2200", "2200 мс", "Баланс (по умолчанию)"),
            ChoiceItem("3500", "3500 мс", "Надёжнее на медленном канале"),
            ChoiceItem("5000", "5000 мс", "Максимум — для очень медленного интернета")
        )
        showChoiceDialog(
            activity, "Таймаут проверки в автотесте",
            "Лимит ожидания ответа для одной цели. Чем больше стратегий проходит, тем точнее выбор.",
            options, p.testTimeoutMs.toString()
        ) { value ->
            p.testTimeoutMs = value.toIntOrNull() ?: 2200
            AppController.toast("Таймаут: ${p.testTimeoutMs} мс")
            refresh()
            timeoutRow.post { timeoutRow.requestFocus() }
        }
    }

    private fun confirmResetTests() {
        showConfirmDialog(
            activity, "Сбросить результаты автотеста?",
            "Будут удалены оценки всех стратегий и сводка последнего теста. Выбранная стратегия и настройки останутся.",
            confirmLabel = "Сбросить", danger = true
        ) {
            AppController.resetTestResults()
            AppController.toast("Результаты автотеста очищены")
            refresh()
            resetRow.post { resetRow.requestFocus() }
        }
    }

    private fun requestBatteryExemption() {
        val p = AppController.prefs
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        intent.data = Uri.parse("package:${activity.packageName}")
        try {
            activity.startActivity(intent)
            p.batteryPromptShown = true
            refresh()
            batteryRow.post { batteryRow.requestFocus() }
        } catch (e: Exception) {
            AppController.toast("Не удалось открыть настройки энергопотребления")
        }
    }

    private fun openDonateDialog() {
        val p = AppController.prefs
        val donateUrl = "https://pay.cloudtips.ru/p/a7b39d5d"
        p.donateShown = true
        refresh()
        showMessageDialog(
            activity, "Поддержать проект",
            "Помочь развитию Zapret TV — донат через CloudTips:\n\n$donateUrl\n\nНажмите «Открыть», чтобы перейти по ссылке в браузере.",
            positive = "Открыть",
            negative = "Закрыть",
            cancelable = true,
            onPositive = {
                val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(donateUrl))
                try {
                    activity.startActivity(browserIntent)
                } catch (e: Exception) {
                    AppController.toast("Не удалось открыть браузер")
                }
            },
            onDismiss = {
                donateRow.post { donateRow.requestFocus() }
            }
        )
    }

    private fun toggleProxyOnly() {
        val p = AppController.prefs
        val wasRunning = AppController.vpnState.name == "RUNNING"
        p.proxyOnly = !p.proxyOnly
        refresh()
        proxyOnlyRow.post { proxyOnlyRow.requestFocus() }
        if (wasRunning) {
            AppController.stopVpn()
            AppController.startVpn()
            AppController.toast(if (p.proxyOnly) "Прокси-режим включён. Обход перезапущен." else "Прокси-режим выключен. Обход перезапущен.")
        } else {
            AppController.toast(if (p.proxyOnly) "Прокси-режим включён. Запустите обход, чтобы применить." else "Прокси-режим выключен.")
        }
    }

    /** Переключить режим локального прокси (Вариант А: без VpnService/TUN). */
    private fun toggleProxyMode() {
        val p = AppController.prefs
        val wasRunning = AppController.proxyState.name == "RUNNING"
        p.proxyMode = !p.proxyMode
        refresh()
        proxyOnlyRow.post { proxyOnlyRow.requestFocus() }
        if (wasRunning) {
            AppController.stopProxy()
            AppController.startProxy()
            AppController.toast(if (p.proxyMode) "Режим прокси включён. Обход перезапущен." else "Режим прокси выключен. Обход перезапущен.")
        } else {
            AppController.toast(if (p.proxyMode) "Режим прокси включён. Нажмите OK на главном экране, чтобы запустить." else "Режим прокси выключен.")
        }
    }

    private fun launchSmartTube() {
        Log.d("ZapretTV", "SettingsScreen: launchSmartTube called")
        val packageName = "com.teamsmart.videomanager.tv"
        try {
            val intent = activity.packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                activity.startActivity(intent)
                val p = AppController.prefs
                if (!p.smartTubePromptShown) {
                    p.smartTubePromptShown = true
                    refresh()
                }
            } else {
                showSmartTubeDownloadDialog()
            }
        } catch (e: Exception) {
            AppController.toast("Не удалось запустить SmartTube")
        }
    }

    /** Ask the user how to get SmartTube: download APK from GitHub latest release. */
    private fun showSmartTubeDownloadDialog() {
        AlertDialog.Builder(activity).apply {
            setTitle("SmartTube не установлен")
            setMessage("Скачать SmartTube APK с GitHub?\n(YouTube для ТВ через SOCKS5-прокси Zapret TV)")
            setPositiveButton("Скачать") { _, _ ->
                downloadSmartTubeApk()
            }
            setNegativeButton("Отмена") { _, _ -> }
            setCancelable(true)
            show()
        }
    }

    private var smartTubeProgress: ProgressDialog? = null

    private fun downloadSmartTubeApk() {
        val p = AppController.prefs
        if (p.proxyMode && AppController.proxyState != AppController.ProxyState.RUNNING) {
            AppController.toast("Прокси не запущен. Включите обход на главном экране, затем попробуйте снова.")
            return
        }
        smartTubeProgress = ProgressDialog(activity).apply {
            setTitle("Скачивание SmartTube")
            setMessage("Получаю ссылку на GitHub…")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            setMax(100)
            setProgress(0)
            setCancelable(true)
            setCanceledOnTouchOutside(false)
            setButton(ProgressDialog.BUTTON_NEGATIVE, "Отмена") { _, _ ->
                cancelSmartTubeDownload()
            }
            show()
        }
        var cancelled = false
        val thread = Thread({
            try {
                Log.d("ZapretTV", "SmartTube download started. proxyMode=${p.proxyMode}, proxyState=${AppController.proxyState}")
                activity.runOnUiThread {
                    smartTubeProgress?.setMessage("Получаю ссылку на GitHub…")
                }
                val info = AppController.updates.fetchSmartTubeApkInfo()
                if (info == null || cancelled) {
                    activity.runOnUiThread {
                        smartTubeProgress?.dismiss()
                        smartTubeProgress = null
                        Log.d("ZapretTV", "SmartTube: fetch info returned null")
                        AppController.toast("Не удалось получить ссылку со SmartTube. Проверьте интернет и попробуйте снова.")
                    }
                    return@Thread
                }
                Log.d("ZapretTV", "SmartTube: asset=${info.name}")
                activity.runOnUiThread {
                    smartTubeProgress?.setMessage("Скачиваю SmartTube APK…")
                }
                val file = AppController.updates.downloadSmartTubeApk(info, cancelled = { cancelled }) { pct, msg ->
                    activity.runOnUiThread {
                        if (pct >= 0) {
                            smartTubeProgress?.setProgress(pct)
                            smartTubeProgress?.setMessage(msg)
                        } else {
                            smartTubeProgress?.setMessage(msg)
                        }
                    }
                }
                activity.runOnUiThread {
                    smartTubeProgress?.dismiss()
                    smartTubeProgress = null
                    if (!cancelled && file != null && file.exists()) {
                        Log.d("ZapretTV", "SmartTube: downloaded ${file.length()} bytes")
                        AppController.toast("SmartTube APK скачан (${(file.length() / 1024 / 1024)} МБ). Открываю установщик…")
                        activity.installSmartTubeApk()
                    } else if (!cancelled) {
                        val err = AppController.updates.downloadError
                        Log.e("ZapretTV", "SmartTube download failed: $err")
                        AppController.toast("Не удалось скачать SmartTube: ${err ?: "ошибка"}. Попробуйте снова.")
                    }
                }
            } catch (e: Exception) {
                Log.e("ZapretTV", "SmartTube download thread crashed: ${e.message}", e)
                activity.runOnUiThread {
                    smartTubeProgress?.dismiss()
                    smartTubeProgress = null
                    AppController.toast("Ошибка скачивания SmartTube: ${e.message}")
                }
            }
        }, "zapret-smarttube-download")
        thread.isDaemon = true
        thread.start()
    }

    private fun cancelSmartTubeDownload() {
        smartTubeProgress?.setMessage("Отмена загрузки…")
    }

    private fun openSmartTubeReleasePage() {
        val uri = Uri.parse("https://github.com/yuliskov/SmartTubeNext/releases/latest")
        val intent = Intent(Intent.ACTION_VIEW, uri)
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            AppController.toast("Не удалось открыть браузер: ${e.message}")
        }
    }

    private fun toggleBlockQuic() {
        val p = AppController.prefs
        val wasRunning = AppController.vpnState.name == "RUNNING"
        p.blockQuic = !p.blockQuic
        Log.d("ZapretTV", "SettingsScreen: blockQuic = ${p.blockQuic}")
        refresh()
        quicRow.post { quicRow.requestFocus() }
        if (wasRunning) {
            AppController.stopVpn()
            AppController.startVpn()
            AppController.toast(if (p.blockQuic) "Блокировка QUIC включена. Обход перезапущен." else "Блокировка QUIC выключена. Обход перезапущен.")
        } else {
            AppController.toast(if (p.blockQuic) "Блокировка QUIC включена. Запустите обход, чтобы применить." else "Блокировка QUIC выключена.")
        }
    }

    private fun editUrl(title: String, row: LinearLayout, defaultHint: String, isApkManifest: Boolean) {
        val p = AppController.prefs
        val current = when {
            title.startsWith("База списков") -> p.listsBaseUrl
            title.startsWith("URL списка стратегий") -> p.strategiesUrl
            title.startsWith("База целей") -> p.sitesBaseUrl
            else -> p.apkManifestUrl
        }
        val msg = if (defaultHint.isNotBlank()) {
            "Оставьте пустым, чтобы использовать значение по умолчанию:\n$defaultHint"
        } else {
            if (isApkManifest) "JSON {versionCode, versionName, apkUrl, notes} или ссылка GitHub API /releases/latest. Пусто — самообновление APK выключено."
            else "Введите URL."
        }
        showInputDialog(
            activity, title, msg,
            initial = current,
            hint = defaultHint.ifBlank { "https://…" },
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            validate = { value ->
                if (value.isNotEmpty() && !value.startsWith("http://", true) && !value.startsWith("https://", true)) {
                    "Ссылка должна начинаться с http:// или https://"
                } else null
            }
        ) { value ->
            when {
                title.startsWith("База списков") -> p.listsBaseUrl = value
                title.startsWith("URL списка стратегий") -> p.strategiesUrl = value
                title.startsWith("База целей") -> p.sitesBaseUrl = value
                else -> p.apkManifestUrl = value
            }
            AppController.toast("Сохранено. Новые источники применятся при следующей проверке обновлений")
            refresh()
            row.post { row.requestFocus() }
        }
    }

    override fun refresh() {
        Log.d("ZapretTV", "SettingsScreen: refresh() called, proxyOnly=${AppController.prefs.proxyOnly}")
        val p = AppController.prefs
        dnsValue.text = p.dns
        dnsValue.setTextColor(Pal.ACCENT)

        fun toggle(v: TextView, on: Boolean) {
            v.text = if (on) "ВКЛ" else "ВЫКЛ"
            v.setTextColor(if (on) Pal.ACCENT else Pal.MUTED)
        }
        toggle(ipv6Value, p.ipv6)
        toggle(autoStartValue, p.autoStart)
        toggle(autoUpdateValue, p.autoUpdate)
        toggle(autoTestValue, p.autoTest)
        timeoutValue.text = "${p.testTimeoutMs} мс"
        timeoutValue.setTextColor(Pal.ACCENT)

        fun urlValue(v: TextView, configured: String, emptyLabel: String) {
            if (configured.isBlank()) {
                v.text = emptyLabel
                v.setTextColor(if (emptyLabel == "не задан") Pal.MUTED else Pal.TEXT_DIM)
            } else {
                val clean = configured.substringAfter("://").trimEnd('/')
                v.text = "изменено"
                v.setTextColor(Pal.ACCENT)
            }
        }
        urlValue(listsUrlValue, p.listsBaseUrl, "по умолчанию")
        urlValue(strategiesUrlValue, p.strategiesUrl, "по умолчанию")
        urlValue(sitesUrlValue, p.sitesBaseUrl, "по умолчанию")
        urlValue(apkUrlValue, p.apkManifestUrl, "не задан")

        batteryValue.text = if (p.batteryPromptShown) "Запрос отправлен" else "Не настроено"
        batteryValue.setTextColor(if (p.batteryPromptShown) Pal.ACCENT else Pal.MUTED)

        donateValue.text = if (p.donateShown) "Открыт" else "—"
        donateValue.setTextColor(if (p.donateShown) Pal.ACCENT else Pal.MUTED)

        proxyValue.text = if (p.proxyMode) "ПРОКСИ (без VpnService)" else if (p.proxyOnly) lanIpPort() else "ВЫКЛ"
        proxyValue.setTextColor(if (p.proxyMode || p.proxyOnly) Pal.ACCENT else Pal.MUTED)

        val smtInstalled = activity.packageManager.getLaunchIntentForPackage("com.teamsmart.videomanager.tv") != null
        val smartTubeAddress = smartTubeProxyAddress()
        smartTubeValue.text = if (smtInstalled) "Установлен • $smartTubeAddress" else "Не установлен • $smartTubeAddress"
        smartTubeValue.setTextColor(if (smtInstalled) Pal.ACCENT else Pal.MUTED)

        quicValue.text = if (p.blockQuic) "ВКЛ" else "ВЫКЛ"
        quicValue.setTextColor(if (p.blockQuic) Pal.ACCENT else Pal.MUTED)
    }

    /** SmartTube работает на этом же ТВ, поэтому loopback доступен во всех режимах прокси. */
    private fun smartTubeProxyAddress(): String {
        val port = if (AppController.prefs.proxyMode) {
            AppController.prefs.proxyPort
        } else {
            ZapretVpnService.PROXY_PORT
        }
        return "127.0.0.1:$port"
    }

    /** Локальный LAN-IP + порт прокси для отображения в настройках. */
    private fun lanIpPort(): String {
        val port = ZapretVpnService.PROXY_PORT
        return try {
            val interfaces: Enumeration<NetworkInterface> = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val addresses: Enumeration<InetAddress> = ni.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (!addr.isLoopbackAddress) {
                        val host = addr.hostAddress
                        if (host != null && host.contains(".")) {
                            return "$host:$port"
                        }
                    }
                }
            }
            "127.0.0.1:$port"
        } catch (_: SocketException) {
            "127.0.0.1:$port"
        }
    }
}
