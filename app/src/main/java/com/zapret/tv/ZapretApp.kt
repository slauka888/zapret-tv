package com.zapret.tv

import android.app.Application
import com.zapret.tv.core.AppController
import com.zapret.tv.services.MaintenanceScheduler

class ZapretApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppController.init(this)
        MaintenanceScheduler.sync(this)
    }
}
