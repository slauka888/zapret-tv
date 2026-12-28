package com.zapret.tv.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.zapret.tv.core.AppController

class AutoTestReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION = "com.zapret.tv.START_AUTO_TEST"
        private const val TAG = "AutoTestReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        Log.d(TAG, "Auto-test triggered via broadcast")
        AppController.startAutoTest()
    }
}