package com.zapret.tv

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.ClipData
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.Toast
import com.zapret.tv.core.AppController
import com.zapret.tv.core.DiagnosticsLogger
import com.zapret.tv.ui.BaseScreen
import com.zapret.tv.ui.DashboardScreen
import com.zapret.tv.ui.ScreenId
import com.zapret.tv.ui.ServicesScreen
import com.zapret.tv.ui.SettingsScreen
import com.zapret.tv.ui.StrategiesScreen
import com.zapret.tv.ui.TrafficScreen
import com.zapret.tv.ui.UpdatesScreen
import com.zapret.tv.ui.dismissActiveDialog
import com.zapret.tv.ui.isDialogActive

class MainActivity : Activity(), AppController.Listener {

    companion object {
        private const val REQ_VPN = 4101
        private const val REQ_POST_NOTIFICATIONS = 4102
        private const val KEY_STACK = "nav_stack"
    }

    private lateinit var container: FrameLayout
    private val stack = ArrayList<ScreenId>()
    private var screen: BaseScreen? = null
    private var continueApkInstallOnResume = false
    private val updateFlowPrefs by lazy { getSharedPreferences("zapret_update_flow", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = FrameLayout(this).apply {
            setBackgroundColor(0xFF070B14.toInt())
        }
        setContentView(container, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        val restored = savedInstanceState?.getStringArrayList(KEY_STACK).orEmpty()
            .mapNotNull { name -> try { ScreenId.valueOf(name) } catch (_: Exception) { null } }
        if (restored.isEmpty()) stack.add(ScreenId.DASHBOARD) else stack.addAll(restored)
        render()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            try {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIFICATIONS)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppController.addListener(this)
        AppController.maybeAutoUpdateOnLaunch()
        AppController.consumePendingAutoTest()
        screen?.refresh()
    }

    override fun onResume() {
        super.onResume()
        enterImmersive()
        screen?.refresh()
        if (continueApkInstallOnResume || updateFlowPrefs.getBoolean("pending_apk_install", false)) {
            val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()
            if (canInstall) {
                continueApkInstallOnResume = false
                updateFlowPrefs.edit().remove("pending_apk_install").apply()
                container.post { installApkUpdate() }
            } else {
                continueApkInstallOnResume = false
                AppController.toast("Разрешите установку неизвестных приложений для Zapret TV и вернитесь сюда — APK уже скачан, повторная загрузка не нужна")
            }
        }
    }

    override fun onStop() {
        AppController.removeListener(this)
        super.onStop()
    }

    override fun onDestroy() {
        dismissActiveDialog()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(KEY_STACK, ArrayList(stack.map { it.name }))
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersive()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (isDialogActive()) {
            dismissActiveDialog()
            return
        }
        if (stack.size > 1) {
            goBack()
        } else {
            super.onBackPressed()
        }
    }

    // ------------------------------------------------------------ navigation

    private fun createScreen(id: ScreenId): BaseScreen = when (id) {
        ScreenId.DASHBOARD -> DashboardScreen(this)
        ScreenId.SERVICES -> ServicesScreen(this)
        ScreenId.STRATEGIES -> StrategiesScreen(this)
        ScreenId.TRAFFIC -> TrafficScreen(this)
        ScreenId.UPDATES -> UpdatesScreen(this)
        ScreenId.SETTINGS -> SettingsScreen(this)
    }

    private fun render() {
        dismissActiveDialog()
        val old = screen
        old?.onHidden()
        val id = stack.lastOrNull() ?: ScreenId.DASHBOARD
        val next = createScreen(id)
        screen = next
        container.removeAllViews()
        val view = next.build()
        container.addView(view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        next.onShown()
        container.post {
            if (screen === next) next.requestInitialFocus()
        }
    }

    fun navigate(id: ScreenId) {
        if (stack.lastOrNull() == id) return
        stack.add(id)
        render()
    }

    fun goBack() {
        dismissActiveDialog()
        if (stack.size > 1) {
            stack.removeAt(stack.size - 1)
            render()
        } else {
            finish()
        }
    }

    // ------------------------------------------------------------ actions used by screens

    fun toggleVpn() {
        Log.d("ZapretTV", "toggleVpn() called. vpnState=${AppController.vpnState} proxyState=${AppController.proxyState} proxyMode=${AppController.prefs.proxyMode}")
        if (AppController.prefs.proxyMode) {
            // Вариант А: локальный SOCKS5-прокси без VpnService
            when (AppController.proxyState) {
                AppController.ProxyState.RUNNING, AppController.ProxyState.STARTING -> AppController.stopProxy()
                AppController.ProxyState.STOPPING -> AppController.toast("Подождите, прокси останавливается…")
                AppController.ProxyState.STOPPED -> {
                    if (AppController.testing) {
                        AppController.toast("Идёт автотест стратегий — дождитесь завершения или остановите его")
                        return
                    }
                    AppController.startProxy()
                }
            }
        } else {
            // Вариант Б: VpnService + TUN
            when (AppController.vpnState) {
                AppController.VpnState.RUNNING, AppController.VpnState.STARTING -> AppController.stopVpn()
                AppController.VpnState.STOPPING -> AppController.toast("Подождите, VPN останавливается…")
                AppController.VpnState.STOPPED -> {
                    if (AppController.testing) {
                        AppController.toast("Идёт автотест стратегий — дождитесь завершения или остановите его")
                        return
                    }
                    startVpnWithConsent()
                }
            }
        }
    }

    private fun startVpnWithConsent() {
        Log.d("ZapretTV", "startVpnWithConsent() called. proxyOnly=${AppController.prefs.proxyOnly}")
        val prepareIntent = try { VpnService.prepare(this) } catch (_: Throwable) { null }
        if (prepareIntent != null) {
            Log.d("ZapretTV", "VpnService.prepare() returned intent - requesting VPN permission from user")
            try {
                startActivityForResult(prepareIntent, REQ_VPN)
            } catch (t: Throwable) {
                AppController.toast("Не удалось открыть запрос разрешения VPN: ${t.message}")
            }
        } else {
            Log.d("ZapretTV", "VpnService.prepare() returned null - already has permission, starting VPN directly")
            AppController.startVpn()
        }
    }

    @Deprecated("Activity result API is not available without AndroidX; this still works on all supported versions.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN) {
            Log.d("ZapretTV", "onActivityResult REQ_VPN resultCode=$resultCode")
            if (resultCode == Activity.RESULT_OK) {
                AppController.startVpn()
            } else {
                AppController.toast("Без разрешения VPN DPI-обход не запустится")
                Log.d("ZapretTV", "VPN permission denied by user")
            }
        }
    }

    /** Jump to the strategies screen and (re)start the auto-test. */
    fun openAutoTest() {
        dismissActiveDialog()
        val alreadyTesting = AppController.testing
        navigate(ScreenId.STRATEGIES)
        if (!alreadyTesting) {
            container.post { AppController.startAutoTest() }
        }
    }

    /**
     * Build a privacy-redacted archive locally and open the Android share sheet.
     * Zapret TV never uploads the archive automatically.
     */
    fun shareDiagnostics() {
        AppController.toast("Готовлю диагностический архив…")
        Thread({
            try {
                DiagnosticsLogger.export(applicationContext)
                runOnUiThread {
                    val uri = Uri.Builder()
                        .scheme("content")
                        .authority(packageName + ".apkprovider")
                        .appendPath("diagnostics.zip")
                        .build()
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(contentResolver, "Zapret TV diagnostics", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try {
                        startActivity(Intent.createChooser(send, "Отправить диагностический архив"))
                    } catch (t: Throwable) {
                        Toast.makeText(this, "Архив создан, но приложение для отправки не найдено", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    Toast.makeText(this, "Не удалось создать диагностический архив", Toast.LENGTH_LONG).show()
                }
            }
        }, "zapret-diagnostics-export").apply {
            isDaemon = true
            start()
        }
    }

    fun installApkUpdate() {
        val file = AppController.updates.apkFile
        if (!file.exists() || file.length() < 100 * 1024) {
            AppController.toast("APK ещё не скачан")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            continueApkInstallOnResume = true
            updateFlowPrefs.edit().putBoolean("pending_apk_install", true).apply()
            AppController.toast("Один раз разрешите установку неизвестных приложений для Zapret TV")
            try {
                startActivity(Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                ))
            } catch (_: Throwable) {
                try {
                    startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                } catch (_: Throwable) {
                    continueApkInstallOnResume = false
                    updateFlowPrefs.edit().remove("pending_apk_install").apply()
                }
            }
            return
        }
        val uri = Uri.Builder()
            .scheme("content")
            .authority("$packageName.apkprovider")
            .appendPath("update.apk")
            .build()
        try {
            grantUriPermission("com.android.packageinstaller", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) {
        }
        try {
            grantUriPermission("com.google.android.packageinstaller", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) {
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (t: Throwable) {
            AppController.toast("Не удалось открыть установщик: ${t.message}")
        }
    }

    /** Install the downloaded SmartTube APK via the file provider. */
    fun installSmartTubeApk() {
        val file = AppController.updates.smartTubeApkFile
        if (!file.exists() || file.length() < 100 * 1024) {
            AppController.toast("SmartTube APK ещё не скачан")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            AppController.toast("Разрешите установку неизвестных приложений для Zapret TV и вернитесь")
            try {
                startActivity(Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                ))
            } catch (_: Throwable) {
                try {
                    startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                } catch (_: Throwable) {
                }
            }
            return
        }
        val uri = Uri.Builder()
            .scheme("content")
            .authority("$packageName.apkprovider")
            .appendPath("smarttube.apk")
            .build()
        try {
            grantUriPermission("com.android.packageinstaller", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) {}
        try {
            grantUriPermission("com.google.android.packageinstaller", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) {}
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (t: Throwable) {
            AppController.toast("Не удалось открыть установщик: ${t.message}")
        }
    }

    // ------------------------------------------------------------ AppController.Listener

    override fun onAppChanged() {
        if (isFinishing || isDestroyed) return
        try {
            screen?.refresh()
        } catch (_: Throwable) {
        }
    }

    override fun onToast(message: String) {
        if (isFinishing || isDestroyed) return
        try {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------ system UI

    private fun enterImmersive() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(false)
                window.insetsController?.let { c ->
                    c.hide(WindowInsets.Type.systemBars())
                    c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = (
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                or View.SYSTEM_UI_FLAG_FULLSCREEN
                                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        )
            }
        } catch (_: Throwable) {
        }
    }
}
