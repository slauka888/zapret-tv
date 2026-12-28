package com.zapret.tv.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.zapret.tv.core.AppController
import com.zapret.tv.data.Prefs

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON" &&
            action != Intent.ACTION_REBOOT
        ) return
        try {
            MaintenanceScheduler.sync(context)
            val prefs = Prefs(context)
            if (prefs.autoStart) {
                AppController.startVpnFromBoot()
            }
        } catch (t: Throwable) {
            Log.w("ZapretBoot", "Boot handling failed", t)
        }
    }
}
