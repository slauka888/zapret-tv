package com.zapret.tv.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import com.zapret.tv.MainActivity
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.TunOptions
import java.io.File

/**
 * VpnService на базе sing-box (libbox.aar).
 * Поддерживает VLESS, REALITY, XHTTP, Hysteria2, TUIC.
 *
 * TODO: реализовать PlatformInterface, загрузку конфига, жизненный цикл.
 */
class SingBoxVpnService : VpnService() {
    companion object {
        private const val TAG = "SingBoxVpn"
        const val ACTION_START = "com.zapret.tv.action.SB_VPN_START"
        const val ACTION_STOP = "com.zapret.tv.action.SB_VPN_STOP"
    }

    private var tunPfd: ParcelFileDescriptor? = null
    private var platformInterface: PlatformInterface? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startVpn()
            ACTION_STOP -> stopVpn()
        }
        return Service.START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startVpn() {
        try {
            startForegroundCompat("Запуск sing-box VPN…")
            // TODO: реализовать PlatformInterface, загрузить конфиг, запустить libbox
            Log.d(TAG, "SingBoxVpnService started (skeleton)")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start", t)
        }
    }

    private fun stopVpn() {
        try {
            tunPfd?.close()
            tunPfd = null
            stopForegroundCompat()
            stopSelf()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to stop", t)
        }
    }

    private fun createChannel() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel("singbox_vpn") == null) {
                val channel = NotificationChannel("singbox_vpn", "Zapret TV (sing-box)", NotificationManager.IMPORTANCE_LOW)
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun startForegroundCompat(text: String) {
        val notification = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            Notification.Builder(this, "singbox_vpn")
        } else {
            Notification.Builder(this)
        }.setContentTitle("Zapret TV").setContentText(text).setSmallIcon(android.R.drawable.ic_dialog_info).build()
        startForeground(1002, notification)
    }

    private fun stopForegroundCompat() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                stopForeground(Service.STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {}
    }
}