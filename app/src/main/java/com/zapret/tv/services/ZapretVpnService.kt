package com.zapret.tv.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import com.zapret.tv.MainActivity
import com.zapret.tv.R
import com.zapret.tv.core.AppController
import com.zapret.tv.core.DiagnosticsLogger
import com.zapret.tv.core.NativeEngine
import com.zapret.tv.core.ProxySession
import java.util.concurrent.Executors

/**
 * VpnService hosting the user-space DPI bypass:
 * tun (VpnService) -> hev-socks5-tunnel -> ByeDPI SOCKS5 on 127.0.0.1:1080 -> internet.
 *
 * Start/stop/restart transitions are serialised on a single worker thread.
 * A stop never tears the service down immediately: it leaves a short grace
 * window so that a pending restart (settings change, strategy switch, end of
 * auto-test) can cancel the teardown and reuse the same foreground service.
 */
class ZapretVpnService : VpnService() {

    companion object {
        private const val TAG = "ZapretVpn"
        const val ACTION_START = "com.zapret.tv.action.VPN_START"
        const val ACTION_STOP = "com.zapret.tv.action.VPN_STOP"
        private const val CHANNEL_ID = "zapret_vpn"
        private const val NOTIFICATION_ID = 1001
        const val PROXY_PORT = 1080
        private const val TEARDOWN_GRACE_MS = 450L

        fun start(context: Context) {
            val intent = Intent(context, ZapretVpnService::class.java).setAction(ACTION_START)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Cannot start VPN service", t)
                AppController.onVpnStopped("Не удалось запустить VPN-сервис: ${t.message}")
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, ZapretVpnService::class.java).setAction(ACTION_STOP)
            try {
                context.startService(intent)
            } catch (t: Throwable) {
                Log.e(TAG, "Cannot send stop to VPN service", t)
            }
        }
    }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "zapret-vpn-worker").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    // All fields below are guarded by lock unless marked volatile.
    private val lock = Any()
    private var phase = "IDLE" // IDLE, STARTING, RUNNING, STOPPING
    private var stopRequested = false
    private var startAfterStop = false
    private var teardownScheduled = false

    private var proxySession: ProxySession? = null
    private var tun: ParcelFileDescriptor? = null
    private var tunnelThread: Thread? = null
    private var icmpProxy: IcmpTunnelProxy? = null

    @Volatile
    private var tunnelExit: Int? = null

    @Volatile
    private var currentNotificationText: String = "Запуск DPI-обхода…"

    private class StartAbort(val userMessage: String?) : Exception(userMessage ?: "aborted")

    private val teardownRunnable = Runnable {
        val tearDown = synchronized(lock) {
            teardownScheduled = false
            phase == "IDLE"
        }
        if (tearDown) {
            stopForegroundCompat()
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart()
            ACTION_STOP -> handleStop()
            else -> {
                // Restarted by the system without a sticky intent: do not run blind.
                if (intent == null) {
                    AppController.onVpnStopped(null)
                    stopSelf()
                }
            }
        }
        return Service.START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        return super.onBind(intent)
    }

    private fun handleStart() {
        try {
            // Must be called for every startForegroundService() request.
            startForegroundCompat(currentNotificationText.ifBlank { "Запуск DPI-обхода…" })
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground failed", t)
            AppController.onVpnStopped("Не удалось запустить foreground-сервис: ${t.message}")
            shutdownService()
            return
        }
        var launch = false
        var refresh = false
        mainHandler.removeCallbacks(teardownRunnable)
        synchronized(lock) {
            teardownScheduled = false
            when (phase) {
                "IDLE" -> {
                    phase = "STARTING"
                    stopRequested = false
                    startAfterStop = false
                    launch = true
                }
                "RUNNING" -> {
                    refresh = true
                }
                "STARTING" -> {
                    if (stopRequested) {
                        // A stop is pending while the worker is still starting;
                        // let it abort cleanly and start again right after.
                        startAfterStop = true
                    }
                }
                "STOPPING" -> {
                    // Stop is in flight on the worker: restart once it finishes.
                    startAfterStop = true
                }
            }
        }
        when {
            launch -> {
                AppController.onVpnStarting()
                executor.execute { doStart() }
            }
            refresh -> updateNotification(currentNotificationText)
        }
    }

    private fun handleStop() {
        var launchStop = false
        var alreadyIdle = false
        mainHandler.removeCallbacks(teardownRunnable)
        synchronized(lock) {
            teardownScheduled = false
            startAfterStop = false
            stopRequested = true
            when (phase) {
                "IDLE" -> alreadyIdle = true
                "RUNNING" -> {
                    phase = "STOPPING"
                    launchStop = true
                }
                "STARTING" -> {
                    // The start worker checks stopRequested and cleans up itself.
                }
                "STOPPING" -> {}
            }
        }
        if (launchStop) {
            executor.execute { doStop() }
        } else if (alreadyIdle) {
            AppController.onVpnStopped(null)
            stopForegroundCompat()
            stopSelf()
        }
    }

    override fun onRevoke() {
        handleStop()
        super.onRevoke()
    }

    private fun isStopRequested(): Boolean = synchronized(lock) { stopRequested }

    private fun doStart() {
        Log.d(TAG, "doStart() entered. proxyOnly=${AppController.prefs.proxyOnly} blockQuic=${AppController.prefs.blockQuic}")
        DiagnosticsLogger.event(
            "vpn.start.begin",
            "proxyOnly=" + AppController.prefs.proxyOnly +
                ";blockQuic=" + AppController.prefs.blockQuic +
                ";strategy=" + AppController.strategies.selected().id
        )
        try {
            if (isStopRequested()) throw StartAbort(null)
            val strategy = AppController.strategies.selected()
            val proxyOnly = AppController.prefs.proxyOnly
            AppController.onVpnDetail(if (proxyOnly) "Запуск SOCKS5-прокси…" else "Запуск прокси ByeDPI…")
            AppController.beginVpnSessionTelemetry()
            val bindAddress = if (proxyOnly) "0.0.0.0" else "127.0.0.1"
            val args = AppController.strategies.resolveArgs(strategy, PROXY_PORT, bindAddress)
            val session = ProxySession(args, tag = "vpn", onEvent = { obj -> AppController.onTelemetryEvent(obj) })
            Log.d(TAG, "ProxySession created, starting proxy...")
            synchronized(lock) { proxySession = session }
            session.start()
            val ready = session.awaitReady(PROXY_PORT, 5500L, cancelled = { isStopRequested() })
            Log.d(TAG, "Proxy ready=$ready")
            if (!ready) {
                DiagnosticsLogger.event("vpn.proxy.failed", "cancelled=" + isStopRequested())
                if (isStopRequested()) throw StartAbort(null)
                throw StartAbort("Прокси ByeDPI не запустился. Проверьте выбранную стратегию")
            }
            DiagnosticsLogger.event("vpn.proxy.ready", "port=" + PROXY_PORT)
            if (isStopRequested()) throw StartAbort(null)

            if (!proxyOnly) {
                AppController.onVpnDetail("Создание VPN-туннеля…")
                Log.d(TAG, "Building VPN interface (TUN)...")
                val tunFd = buildVpnInterface()
                synchronized(lock) { tun = tunFd }
                Log.d(TAG, "TUN interface created, fd=${tunFd.fd}")

                tunnelExit = null
                val useIcmp = AppController.prefs.blockQuic
                DiagnosticsLogger.event(
                    "vpn.tun.established",
                    "ipv6=" + AppController.prefs.ipv6 + ";quicBlock=" + useIcmp
                )
                val tt = Thread({
                    val rc = if (useIcmp) {
                        Log.d(TAG, "Starting IcmpTunnelProxy (ICMP+DoH)...")
                        val proxy = IcmpTunnelProxy(tunFd, NativeEngine.tunnelConfig(PROXY_PORT)) { code -> tunnelExit = code }
                        synchronized(lock) { icmpProxy = proxy }
                        proxy.start()
                        proxy.awaitExit()
                        tunnelExit ?: -99
                    } else {
                        Log.d(TAG, "Starting hev tunnel (blockQuic=0)...")
                        try {
                            NativeEngine.nativeStartTunnelWithQuicBlock(NativeEngine.tunnelConfig(PROXY_PORT), tunFd.fd, 0)
                        } catch (t: Throwable) {
                            Log.e(TAG, "hev tunnel crashed", t)
                            -99
                        }
                    }
                    Log.d(TAG, "hev tunnel exited with code $rc")
                    DiagnosticsLogger.event("vpn.tunnel.exited", "code=" + rc)
                    tunnelExit = rc
                    onTunnelThreadExited(rc)
                }, "zapret-tunnel")
                tt.isDaemon = true
                synchronized(lock) { tunnelThread = tt }
                tt.start()

                try { Thread.sleep(160L) } catch (_: InterruptedException) {}
                if (isStopRequested()) throw StartAbort(null)
                val exit = tunnelExit
                if (exit != null) throw StartAbort("Туннель hev-socks5 не запустился (код $exit)")
                if (!session.isProxyAlive()) throw StartAbort("Прокси ByeDPI неожиданно завершился")
            }

            synchronized(lock) {
                if (stopRequested) throw StartAbort(null)
                phase = "RUNNING"
                startAfterStop = false
            }
            AppController.onVpnRunning()
            Log.d(TAG, "VPN/TUN started successfully. proxyOnly=$proxyOnly blockQuic=${AppController.prefs.blockQuic}")
            updateNotification(if (proxyOnly) "Прокси активен • ${strategy.name}" else "Обход активен • ${strategy.name}")
        } catch (abort: StartAbort) {
            DiagnosticsLogger.event("vpn.start.aborted", abort.userMessage ?: "cancelled")
            cleanupEngine()
            afterCleanup(abort.userMessage)
        } catch (t: Throwable) {
            Log.e(TAG, "Engine start failed", t)
            val message = t.message ?: t.javaClass.simpleName
            DiagnosticsLogger.event("vpn.start.failed", message)
            cleanupEngine()
            afterCleanup("Ошибка запуска: $message")
        }
    }

    private fun doStop() {
        // Allow an ACTION_STOP delivered while still STARTING to also reach here.
        cleanupEngine()
        afterCleanup(null)
    }

    /**
     * Called on the worker after cleanupEngine() made the service IDLE.
     * Tells AppController that the VPN stopped (it may immediately request a
     * restart via ZapretVpnService.start()) and either restarts directly (a
     * start request arrived during the stop) or schedules the teardown.
     */
    private fun afterCleanup(message: String?) {
        AppController.onVpnStopped(message)
        val restartNow: Boolean
        synchronized(lock) {
            if (startAfterStop) {
                startAfterStop = false
                stopRequested = false
                phase = "STARTING"
                restartNow = true
            } else {
                restartNow = false
            }
        }
        if (restartNow) {
            mainHandler.removeCallbacks(teardownRunnable)
            synchronized(lock) { teardownScheduled = false }
            AppController.onVpnStarting()
            executor.execute { doStart() }
        } else {
            scheduleTeardown()
        }
    }

    private fun scheduleTeardown() {
        val schedule = synchronized(lock) {
            if (phase == "IDLE" && !teardownScheduled) {
                teardownScheduled = true
                true
            } else {
                false
            }
        }
        if (schedule) {
            mainHandler.removeCallbacks(teardownRunnable)
            mainHandler.postDelayed(teardownRunnable, TEARDOWN_GRACE_MS)
        }
    }

    private fun shutdownService() {
        mainHandler.removeCallbacks(teardownRunnable)
        synchronized(lock) { teardownScheduled = false }
        stopForegroundCompat()
        stopSelf()
    }

    private fun onTunnelThreadExited(rc: Int) {
        Log.d(TAG, "onTunnelThreadExited(rc=$rc)")
        var schedule = false
        synchronized(lock) {
            if (phase == "RUNNING" && !stopRequested) {
                phase = "STOPPING"
                schedule = true
            }
        }
        if (schedule) {
            executor.execute {
                cleanupEngine()
                afterCleanup("Туннель hev-socks5 остановился (код $rc)")
            }
        }
    }

    /** Release native resources. Must run on the worker executor (or a cleanup thread). */
    private fun cleanupEngine() {
        DiagnosticsLogger.event("vpn.cleanup.begin")
        Log.d(TAG, "cleanupEngine() called")
        try { synchronized(lock) { icmpProxy?.stop(); icmpProxy = null } } catch (_: Throwable) {}
        try { NativeEngine.nativeStopTunnel() } catch (_: Throwable) {}
        val tt = synchronized(lock) { tunnelThread.also { tunnelThread = null } }
        if (tt != null && tt !== Thread.currentThread()) {
            try { tt.join(1300) } catch (_: InterruptedException) {}
            if (tt.isAlive) {
                // Closing the tun fd is the last resort to unblock a stuck tunnel.
                try { synchronized(lock) { tun?.close(); tun = null } } catch (_: Throwable) {}
                try { tt.join(700) } catch (_: InterruptedException) {}
            }
        }
        val ps = synchronized(lock) { proxySession.also { proxySession = null } }
        if (ps != null) {
            ps.stopAndJoin(3200, 1500)
        }
        AppController.finishVpnSessionTelemetry()
        try { synchronized(lock) { tun?.close(); tun = null } } catch (_: Throwable) {}
        tunnelExit = null
        synchronized(lock) {
            phase = "IDLE"
            stopRequested = false
        }
        DiagnosticsLogger.event("vpn.cleanup.finished")
        Log.d(TAG, "cleanupEngine() done. phase=IDLE")
    }

    private fun buildVpnInterface(): ParcelFileDescriptor {
        Log.d(TAG, "buildVpnInterface() - creating TUN builder")
        val builder = Builder()
        builder.setSession("Zapret TV")
        try {
            builder.setConfigureIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        } catch (_: Throwable) {}

        builder.addAddress("10.10.10.10", 32)
        builder.addRoute("0.0.0.0", 0)
        // IPv6 отключён по умолчанию: Google AI рекомендует не добавлять IPv6-маршруты,
        // т.к. трафик уходит мимо TUN по IPv6, где DPI работает иначе.
        if (AppController.prefs.ipv6) {
            Log.d(TAG, "IPv6 enabled in TUN")
            builder.addAddress("fd00::1", 128)
            builder.addRoute("::", 0)
        } else {
            Log.d(TAG, "IPv6 disabled in TUN (recommended for DPI bypass)")
        }
        val dns = AppController.prefs.dns.trim()
        if (dns.isNotEmpty()) {
            try {
                builder.addDnsServer(dns)
                Log.d(TAG, "DNS server set to $dns")
            } catch (t: Throwable) {
                throw IllegalStateException("Некорректный DNS-сервер: $dns")
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        try {
            builder.addDisallowedApplication(packageName)
        } catch (t: Throwable) {
            Log.w(TAG, "addDisallowedApplication failed", t)
        }
        Log.d(TAG, "Establishing TUN interface...")
        return builder.establish() ?: throw IllegalStateException("VPN не создан (нет разрешения?)")
    }

    // ------------------------------------------------------------- notifications

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID, "Zapret TV VPN", NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Статус DPI-обхода"
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_SECRET
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(text: String): Notification {
        val launch = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ZapretVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        val stopIcon = android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_zapret)
        return b.setSmallIcon(R.drawable.ic_stat_zapret)
            .setContentTitle("Zapret TV")
            .setContentText(text)
            .setContentIntent(launch)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(stopIcon, "Остановить", stop).build())
            .build()
    }

    private fun startForegroundCompat(text: String) {
        currentNotificationText = text
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        currentNotificationText = text
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Throwable) {}
    }

    private fun stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(Service.STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {}
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(teardownRunnable)
        val needsCleanup: Boolean
        synchronized(lock) {
            teardownScheduled = false
            startAfterStop = false
            needsCleanup = phase != "IDLE" || stopRequested
            if (needsCleanup) {
                stopRequested = true
                phase = "STOPPING"
            }
        }
        executor.shutdownNow()
        if (needsCleanup) {
            // System-initiated destroy: never block the main thread on native
            // teardown; run it on a short-lived daemon thread instead.
            Thread({
                try { cleanupEngine() } catch (_: Throwable) {}
                try { AppController.onVpnStopped(null) } catch (_: Throwable) {}
                try { stopForegroundCompat() } catch (_: Throwable) {}
            }, "zapret-vpn-destroy").apply {
                isDaemon = true
                start()
            }
        }
        super.onDestroy()
    }
}
