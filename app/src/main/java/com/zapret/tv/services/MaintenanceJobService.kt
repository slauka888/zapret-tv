package com.zapret.tv.services

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import com.zapret.tv.core.AppController

/**
 * Periodic background maintenance: refresh lists/strategies and optionally run
 * the strategy auto-test. APK self-update checks happen here too (new version
 * info is stored for the Updates screen; installing always requires the user).
 */
class MaintenanceJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        if (params == null) return false
        AppController.performScheduledMaintenance {
            try { jobFinished(params, false) } catch (_: Throwable) {}
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        // Keep the job scheduled; cancel a test that was started by this job.
        try {
            if (AppController.testing) AppController.cancelAutoTest()
        } catch (t: Throwable) {
            Log.w("ZapretJob", "onStopJob", t)
        }
        return true
    }
}
