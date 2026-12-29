package com.zapret.tv.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.zapret.tv.data.Prefs
import com.zapret.tv.data.ServiceRepository
import com.zapret.tv.data.StrategyRepository
import com.zapret.tv.data.StrategyResult
import com.zapret.tv.data.UpdateManager
import com.zapret.tv.data.UpdateReport
import com.zapret.tv.services.ZapretVpnService
import android.util.Log
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single in-process application controller. Owns shared state, coordinates
 * the VPN service, strategy auto-testing and background updates.
 */
object AppController {
    private const val TAG = "ZapretTV"

    enum class VpnState { STOPPED, STARTING, RUNNING, STOPPING }
    enum class ProxyState { STOPPED, STARTING, RUNNING, STOPPING }

    interface Listener {
        fun onAppChanged()
        fun onToast(message: String) {}
    }

    lateinit var appContext: Context
        private set
    lateinit var prefs: Prefs
        private set
    lateinit var strategies: StrategyRepository
        private set
    lateinit var services: ServiceRepository
        private set
    lateinit var traffic: TrafficStore
        private set
    lateinit var updates: UpdateManager
        private set

    private lateinit var tester: StrategyTester

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile
    var vpnState: VpnState = VpnState.STOPPED
        private set

    @Volatile
    var vpnDetail: String = ""
        private set

    @Volatile
    var vpnError: String? = null
        private set

    // ---------------------------------------------------------------- Proxy (Вариант А)

    @Volatile
    var proxyState: ProxyState = ProxyState.STOPPED
        private set

    @Volatile
    var proxyDetail: String = ""
        private set

    @Volatile
    var proxyError: String? = null
        private set

    private lateinit var proxySession: ProxySession

    @Volatile
    var testing: Boolean = false
        private set

    @Volatile
    var testProgress: TestProgress? = null
        private set

    @Volatile
    var testBest: StrategyResult? = null
        private set

    @Volatile
    var testSummary: String = ""
        private set

    @Volatile
    var updateChecking: Boolean = false
        private set

    @Volatile
    var updateSummary: String = ""
        private set

    @Volatile
    private var apkDownloadActive = false

    @Volatile
    private var autoUpdateAttempted = false

    private val testCancel = AtomicBoolean(false)
    private val downloadCancel = AtomicBoolean(false)
    private val trafficNotifyLock = Any()
    private var trafficNotifyScheduled = false
    private var pendingTestAfterStop = false
    private var testRestartAfter = false
    private var pendingStartAfterStop = false
    private var pendingTestCompletion: (() -> Unit)? = null

    private val trafficNotifyRunnable = Runnable {
        synchronized(trafficNotifyLock) { trafficNotifyScheduled = false }
        dispatchChanged()
    }

    fun init(context: Context) {
        Log.d(TAG, "AppController.init() called")
        appContext = context.applicationContext
        prefs = Prefs(appContext)
        strategies = StrategyRepository(appContext, prefs)
        services = ServiceRepository(appContext, prefs)
        traffic = TrafficStore()
        traffic.tagResolver = { host, ip -> services.tagFor(host, ip) }
        updates = UpdateManager(appContext, prefs, strategies)
        tester = StrategyTester(prefs, strategies, services)
        testSummary = prefs.lastTestSummary
        Log.d(TAG, "AppController.init() done. strategies=${strategies.strategies.size}, lastTestSummary='$testSummary'")
    }

    // ---------------------------------------------------------------- listeners

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    private fun dispatchChanged() {
        for (l in listeners) {
            try { l.onAppChanged() } catch (_: Exception) {}
        }
    }

    private fun dispatchToast(message: String) {
        for (l in listeners) {
            try { l.onToast(message) } catch (_: Exception) {}
        }
    }

    /** Immediate UI notification; safe from any thread. */
    fun notifyNow() {
        if (Looper.myLooper() == Looper.getMainLooper()) dispatchChanged()
        else mainHandler.post { dispatchChanged() }
    }

    /** Throttled notification for high-rate telemetry/download progress. */
    fun notifyThrottled() {
        mainHandler.post {
            synchronized(trafficNotifyLock) {
                if (!trafficNotifyScheduled) {
                    trafficNotifyScheduled = true
                    mainHandler.postDelayed(trafficNotifyRunnable, 180L)
                }
            }
        }
    }

    fun toast(message: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) dispatchToast(message)
        else mainHandler.post { dispatchToast(message) }
    }

    // ---------------------------------------------------------------- VPN control

    /** Request VPN start. The caller (Activity) must have obtained VPN consent. */
    fun startVpn() {
        mainHandler.post {
            Log.d(TAG, "startVpn() called. state=$vpnState testing=$testing")
            if (testing) {
                toast("Идёт автотест стратегий — дождитесь завершения или остановите его")
                return@post
            }
            if (vpnState == VpnState.STOPPED) {
                vpnError = null
                vpnState = VpnState.STARTING
                vpnDetail = "Запуск VPN…"
                notifyNow()
                Log.d(TAG, "Calling ZapretVpnService.start()")
                ZapretVpnService.start(appContext)
            } else {
                Log.w(TAG, "startVpn() ignored: state=$vpnState")
            }
        }
    }

    fun stopVpn() {
        mainHandler.post {
            Log.d(TAG, "stopVpn() called. state=$vpnState")
            if (vpnState == VpnState.RUNNING || vpnState == VpnState.STARTING) {
                vpnState = VpnState.STOPPING
                vpnDetail = "Остановка…"
                notifyNow()
                ZapretVpnService.stop(appContext)
            } else {
                Log.w(TAG, "stopVpn() ignored: state=$vpnState")
            }
        }
    }

    // ---------------------------------------------------------------- Proxy control (Вариант А)

    /** Запуск ByeDPI в режиме локального SOCKS5-прокси (без VpnService/TUN). */
    fun startProxy() {
        mainHandler.post {
            Log.d(TAG, "startProxy() called. state=$proxyState testing=$testing")
            if (testing) {
                toast("Идёт автотест стратегий — дождитесь завершения или остановите его")
                return@post
            }
            if (proxyState == ProxyState.STOPPED) {
                proxyError = null
                proxyState = ProxyState.STARTING
                proxyDetail = "Запуск SOCKS5-прокси…"
                notifyNow()
                Thread({ doStartProxy() }, "zapret-proxy-start").apply { isDaemon = true; start() }
            } else {
                Log.w(TAG, "startProxy() ignored: state=$proxyState")
            }
        }
    }

    /** Остановка SOCKS5-прокси. */
    fun stopProxy() {
        mainHandler.post {
            Log.d(TAG, "stopProxy() called. state=$proxyState")
            if (proxyState == ProxyState.RUNNING || proxyState == ProxyState.STARTING) {
                proxyState = ProxyState.STOPPING
                proxyDetail = "Остановка…"
                notifyNow()
                doStopProxy()
            } else {
                Log.w(TAG, "stopProxy() ignored: state=$proxyState")
            }
        }
    }

    /** Перезапуск прокси если он активен (применение настроек/стратегии). */
    fun restartProxyIfRunning() {
        mainHandler.post {
            Log.d(TAG, "restartProxyIfRunning() called. state=$proxyState testing=$testing")
            if (proxyState == ProxyState.RUNNING || proxyState == ProxyState.STARTING || proxyState == ProxyState.STOPPING) {
                if (testing) {
                    toast("Настройки применятся после завершения автотеста")
                    return@post
                }
                pendingStartAfterStop = true
                if (proxyState != ProxyState.STOPPING) {
                    proxyState = ProxyState.STOPPING
                    proxyDetail = "Перезапуск…"
                    notifyNow()
                    doStopProxy()
                } else {
                    notifyNow()
                }
            } else {
                Log.w(TAG, "restartProxyIfRunning() ignored: state=$proxyState")
            }
        }
    }

    private fun doStartProxy() {
        val strategy = AppController.strategies.selected()
        val port = prefs.proxyPort
        val bindAddress = "127.0.0.1"
        val args = AppController.strategies.resolveArgs(strategy, port, bindAddress)
        Log.d(TAG, "Starting ByeDPI proxy: port=$port args=$args")
        proxySession = ProxySession(args, tag = "proxy", onEvent = { obj -> AppController.onTelemetryEvent(obj) })
        proxySession.start()
        // Kleine verzögerung, damit ByeDPI успевает создать listening socket
        try { Thread.sleep(300) } catch (_: InterruptedException) {}
        val ready = proxySession.awaitReady(port, 15000L, cancelled = { testing })
        if (!ready) {
            proxyState = ProxyState.STOPPED
            proxyError = "SOCKS5-прокси не запустился. Проверьте стратегию"
            proxyDetail = ""
            notifyNow()
            Log.e(TAG, "Proxy not ready within timeout")
            return
        }
        proxyState = ProxyState.RUNNING
        proxyDetail = ""
        proxyError = null
        notifyNow()
        Log.d(TAG, "SOCKS5 proxy ready on 127.0.0.1:$port")
    }

    private fun doStopProxy() {
        proxySession.stopAndJoin(3000, 1500)
        proxyState = ProxyState.STOPPED
        proxyDetail = ""
        proxyError = null
        notifyNow()
        Log.d(TAG, "SOCKS5 proxy stopped")
    }

    // Called by ProxySession telemetry (any thread)
    fun onProxyRunning() {
        mainHandler.post {
            if (proxyState == ProxyState.STOPPED || proxyState == ProxyState.STARTING) {
                proxyState = ProxyState.RUNNING
                proxyError = null
                notifyNow()
            }
        }
    }

    fun onProxyStopped(error: String?) {
        mainHandler.post {
            proxyState = ProxyState.STOPPED
            proxyDetail = ""
            proxyError = error
            if (error != null) toast(error)
            notifyNow()
            if (pendingStartAfterStop) {
                pendingStartAfterStop = false
                if (!testing) {
                    proxyState = ProxyState.STARTING
                    proxyDetail = "Запуск прокси…"
                    notifyNow()
                    doStartProxy()
                }
            }
        }
    }

    /** Stop and start again if the VPN is currently active (applies settings/strategy). */
    fun restartVpnIfRunning() {
        mainHandler.post {
            Log.d(TAG, "restartVpnIfRunning() called. state=$vpnState testing=$testing")
            if (vpnState == VpnState.RUNNING || vpnState == VpnState.STARTING || vpnState == VpnState.STOPPING) {
                if (testing) {
                    toast("Настройки применятся после завершения автотеста")
                    return@post
                }
                pendingStartAfterStop = true
                if (vpnState != VpnState.STOPPING) {
                    vpnState = VpnState.STOPPING
                    vpnDetail = "Перезапуск…"
                    notifyNow()
                    ZapretVpnService.stop(appContext)
                } else {
                    notifyNow()
                }
            } else {
                Log.w(TAG, "restartVpnIfRunning() ignored: state=$vpnState")
            }
        }
    }

    fun selectStrategy(id: String) {
        mainHandler.post {
            if (testing) {
                toast("Идёт автотест — выбор стратегии недоступен")
                return@post
            }
            val s = strategies.strategies.firstOrNull { it.id == id } ?: return@post
            val old = strategies.selected().id
            strategies.select(id)
            if (old != id) toast("Стратегия: ${s.name}")
            if (vpnState != VpnState.STOPPED) {
                pendingStartAfterStop = true
                if (vpnState != VpnState.STOPPING) {
                    vpnState = VpnState.STOPPING
                    vpnDetail = "Смена стратегии…"
                    ZapretVpnService.stop(appContext)
                }
            }
            notifyNow()
        }
    }

    // Called by ZapretVpnService (any thread)
    fun onVpnStarting() {
        mainHandler.post {
            if (vpnState == VpnState.STOPPED || vpnState == VpnState.STARTING) {
                vpnState = VpnState.STARTING
                vpnError = null
                notifyNow()
            }
        }
    }

    fun onVpnDetail(text: String) {
        mainHandler.post {
            if (vpnState == VpnState.STARTING || vpnState == VpnState.RUNNING) {
                vpnDetail = text
                notifyNow()
            }
        }
    }

    fun onVpnRunning() {
        DiagnosticStore.record(appContext, "app", "vpn_running", mapOf("status" to "running"))
        mainHandler.post {
            if (vpnState == VpnState.STOPPING) return@post
            vpnState = VpnState.RUNNING
            vpnDetail = ""
            vpnError = null
            notifyNow()
        }
    }

    fun onVpnStopped(error: String?) {
        DiagnosticStore.record(appContext, "app", "vpn_stopped", mapOf(
            "status" to if (error == null) "stopped" else "error"
        ))
        mainHandler.post {
            vpnState = VpnState.STOPPED
            vpnDetail = ""
            vpnError = error
            if (error != null) toast(error)
            notifyNow()
            if (pendingTestAfterStop) {
                pendingTestAfterStop = false
                launchAutoTest()
            } else if (pendingStartAfterStop) {
                pendingStartAfterStop = false
                if (!testing) {
                    vpnState = VpnState.STARTING
                    vpnDetail = "Запуск VPN…"
                    notifyNow()
                    ZapretVpnService.start(appContext)
                }
            }
        }
    }

    // Telemetry helpers used by ZapretVpnService (any thread)
    fun beginVpnSessionTelemetry() {
        traffic.reset()
        notifyThrottled()
    }

    fun finishVpnSessionTelemetry() {
        traffic.finishActive()
        notifyThrottled()
    }

    fun onTelemetryEvent(obj: org.json.JSONObject) {
        traffic.onEvent(obj)
        notifyThrottled()
    }

    // ---------------------------------------------------------------- Auto-test

    /**
     * Stop VPN if needed, test all strategies, select the best one and (if the
     * VPN was running before) start it again. Must be called on the main thread.
     */
    fun startAutoTest(completion: (() -> Unit)? = null, restartAfter: Boolean = true) {
        if (testing) {
            toast("Автотест уже идёт")
            completion?.invoke()
            return
        }
        if (strategies.strategies.isEmpty()) {
            toast("Нет доступных стратегий")
            completion?.invoke()
            return
        }
        pendingTestCompletion = completion
        testRestartAfter = restartAfter && (vpnState == VpnState.RUNNING || vpnState == VpnState.STARTING)
        testCancel.set(false)
        when (vpnState) {
            VpnState.STOPPED -> {
                pendingTestAfterStop = false
                launchAutoTest()
            }
            VpnState.RUNNING, VpnState.STARTING -> {
                pendingTestAfterStop = true
                pendingStartAfterStop = false
                vpnState = VpnState.STOPPING
                vpnDetail = "Подготовка к автотесту…"
                notifyNow()
                ZapretVpnService.stop(appContext)
            }
            VpnState.STOPPING -> {
                pendingTestAfterStop = true
                pendingStartAfterStop = false
            }
        }
    }

    fun cancelAutoTest() {
        if (!testing) return
        testCancel.set(true)
        toast("Останавливаю автотест…")
    }

    private fun launchAutoTest() {
        DiagnosticStore.record(appContext, "app", "autotest_started", mapOf("count" to strategies.enabledStrategiesList().size.toString()))
        testing = true
        pendingStartAfterStop = false
        testBest = null
        val total = strategies.strategies.size
        testProgress = TestProgress(0, total, "", "", "подготовка", null)
        notifyNow()
        val thread = Thread({
            val outcome = try {
                tester.run(
                    cancelled = testCancel,
                    onProgress = { p ->
                        testProgress = p
                        testBest = p.best
                        notifyNow()
                    },
                    onResult = { notifyNow() }
                )
            } catch (t: Throwable) {
                TestOutcome(null, null, 0, false, false)
            }
            mainHandler.post { finishAutoTest(outcome) }
        }, "zapret-autotest")
        thread.isDaemon = true
        thread.start()
    }

    private fun finishAutoTest(outcome: TestOutcome) {
        testing = false
        testProgress = null
        testBest = null
        prefs.lastTestAt = System.currentTimeMillis()
        val summary: String = when {
            outcome.cancelled -> "Автотест остановлен"
            outcome.bestId != null -> {
                strategies.select(outcome.bestId)
                val r = strategies.results[outcome.bestId]
                if (r != null) {
                    "Лучшая: ${outcome.bestName} • ${r.passed}/${r.total} целей • ${r.avgMs} мс"
                } else "Лучшая: ${outcome.bestName}"
            }
            else -> "Рабочая стратегия не найдена. Проверьте интернет и включённые сервисы"
        }
        testSummary = summary
        prefs.lastTestSummary = summary
        DiagnosticStore.record(appContext, "app", "autotest_finished", mapOf(
            "strategyId" to (outcome.bestId ?: "none"),
            "status" to if (outcome.cancelled) "cancelled" else if (outcome.anySuccess) "found" else "none",
            "passed" to (outcome.bestId?.let { strategies.results[it]?.passed } ?: 0).toString(),
            "total" to (outcome.bestId?.let { strategies.results[it]?.total } ?: 0).toString()
        ))
        toast(summary)
        notifyNow()
        val cb = pendingTestCompletion
        pendingTestCompletion = null
        try { cb?.invoke() } catch (_: Exception) {}
        if (testRestartAfter) {
            testRestartAfter = false
            if (!testing && vpnState == VpnState.STOPPED) {
                vpnState = VpnState.STARTING
                vpnDetail = "Запуск VPN…"
                notifyNow()
                ZapretVpnService.start(appContext)
            }
        }
    }

    // ---------------------------------------------------------------- Updates / APK

    /** Refresh lists, sites, strategies and (optionally) the APK manifest. */
    fun checkUpdates(manual: Boolean, onDone: ((UpdateReport?) -> Unit)? = null) {
        if (updateChecking || apkDownloadActive || updates.downloading) {
            if (manual) toast("Обновление уже выполняется")
            onDone?.invoke(null)
            return
        }
        updateChecking = true
        if (manual) updateSummary = "Проверка обновлений…"
        notifyNow()
        val thread = Thread({
            val report = try { updates.checkAll(checkApk = true) } catch (t: Throwable) { null }
            if (report != null) {
                services.reload()
                strategies.reload()
            }
            mainHandler.post {
                updateChecking = false
                if (report != null) {
                    updateSummary = report.summary
                    if (manual || report.listsChanged > 0 || report.sitesChanged > 0 || report.strategiesChanged) {
                        toast(report.summary)
                    }
                } else if (manual) {
                    updateSummary = "Не удалось проверить обновления"
                    toast(updateSummary)
                }
                try { onDone?.invoke(report) } catch (_: Exception) {}
                if (report != null && report.strategiesChanged) {
                    // Selected id may no longer exist; repository falls back safely.
                }
                notifyNow()
            }
        }, "zapret-update-check")
        thread.isDaemon = true
        thread.start()
    }

    fun maybeAutoUpdateOnLaunch() {
        if (autoUpdateAttempted) return
        autoUpdateAttempted = true
        if (!prefs.autoUpdate) return
        val now = System.currentTimeMillis()
        val interval = 6L * 3600L * 1000L
        if (now - prefs.lastAutoUpdate < interval) return
        checkUpdates(manual = false)
    }

    // ---------------------------------------------------------------- Boot / periodic job

    fun startVpnFromBoot() {
        mainHandler.post {
            if (testing || vpnState != VpnState.STOPPED) return@post
            vpnError = null
            vpnState = VpnState.STARTING
            vpnDetail = "Автозапуск после включения…"
            notifyNow()
            ZapretVpnService.start(appContext)
        }
    }

    /**
     * Entry point for MaintenanceJobService. Updates content and, when enabled,
     * runs the auto-test while the VPN is not active. onDone is invoked when the
     * job may call jobFinished().
     */
    fun performScheduledMaintenance(onDone: () -> Unit) {
        mainHandler.post {
            val finish = { mainHandler.post { try { onDone() } catch (_: Exception) {} } }
            if (updateChecking || isApkDownloadActive()) {
                finish()
                return@post
            }
            updateChecking = true
            notifyNow()
            val thread = Thread({
                val report = try { updates.checkAll(checkApk = true) } catch (t: Throwable) { null }
                if (report != null) {
                    services.reload()
                    strategies.reload()
                }
                mainHandler.post {
                    updateChecking = false
                    if (report != null) updateSummary = report.summary
                    notifyNow()
                    if (!prefs.autoTest) {
                        finish()
                        return@post
                    }
                    if (testing) {
                        finish()
                        return@post
                    }
                    if (vpnState == VpnState.STOPPED) {
                        val latch = java.util.concurrent.CountDownLatch(1)
                        startAutoTest(completion = { latch.countDown() }, restartAfter = false)
                        // Safety timeout: never keep JobScheduler waiting forever.
                        Thread({
                            try { latch.await(9, java.util.concurrent.TimeUnit.MINUTES) } catch (_: InterruptedException) {}
                            finish()
                        }, "zapret-job-wait").apply { isDaemon = true; start() }
                    } else {
                        prefs.pendingAutoTest = true
                        finish()
                    }
                }
            }, "zapret-job-update")
            thread.isDaemon = true
            thread.start()
        }
    }

    fun consumePendingAutoTest() {
        if (!prefs.autoTest || !prefs.pendingAutoTest) return
        if (testing) return
        prefs.pendingAutoTest = false
        toast("Плановый автотест стратегий…")
        startAutoTest(restartAfter = true)
    }

    fun isApkDownloadActive(): Boolean = apkDownloadActive || updates.downloading

    fun downloadApkUpdate() {
        val info = updates.apkInfo
        if (info == null) {
            toast("Сначала проверьте обновления: новая версия не найдена")
            return
        }
        if (isApkDownloadActive()) return
        apkDownloadActive = true
        downloadCancel.set(false)
        updates.prepareDownload()
        notifyNow()
        val thread = Thread({
            val ok = updates.downloadApk(info) { downloadCancel.get() }
            mainHandler.post {
                apkDownloadActive = false
                if (ok) toast("APK загружен — нажмите «Установить»")
                else if (updates.downloadError != null) toast("Ошибка загрузки: ${updates.downloadError}")
                notifyNow()
            }
        }, "zapret-apk-download")
        thread.isDaemon = true
        thread.start()
        // Worker updates UpdateManager.downloadProgress; a light poll refreshes UI.
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                if (apkDownloadActive) {
                    notifyNow()
                    mainHandler.postDelayed(this, 350L)
                } else notifyNow()
            }
        }, 350L)
    }

    fun cancelApkDownload() {
        if (apkDownloadActive) {
            downloadCancel.set(true)
            updates.noteCancelling()
            notifyNow()
        }
    }

    fun resetTestResults() {
        mainHandler.post {
            if (testing) {
                toast("Идёт автотест — сначала остановите его")
                return@post
            }
            strategies.clearResults()
            prefs.lastTestAt = 0L
            prefs.lastTestSummary = ""
            testSummary = ""
            notifyNow()
        }
    }

    fun deleteDownloadedApk() {
        if (apkDownloadActive) return
        updates.deleteDownloadedApk()
        notifyNow()
    }

    fun onDownloadProgress() {
        notifyThrottled()
    }
}
