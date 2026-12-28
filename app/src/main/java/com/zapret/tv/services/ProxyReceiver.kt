package com.zapret.tv.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.zapret.tv.core.AppController

class ProxyReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION = "com.zapret.tv.START_PROXY"
        private const val TAG = "ProxyReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        Log.d(TAG, "Proxy triggered via broadcast. proxyMode=${AppController.prefs.proxyMode}")
        if (!AppController.prefs.proxyMode) {
            AppController.toast("Режим прокси не включён. Настройте его в Настройки → Режим работы.")
            return
        }
        AppController.startProxy()
    }
}
