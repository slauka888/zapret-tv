package com.zapret.tv.services

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.zapret.tv.core.AppController

object MaintenanceScheduler {
    private const val TAG = "ZapretScheduler"
    const val JOB_ID = 2001
    private const val PERIOD_MS = 12L * 60L * 60L * 1000L

    fun sync(context: Context) {
        try {
            val prefs = if (com.zapret.tv.core.AppController.let { runCatching { it.prefs }.isSuccess }) {
                AppController.prefs
            } else {
                com.zapret.tv.data.Prefs(context)
            }
            val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (!prefs.autoUpdate && !prefs.autoTest) {
                js.cancel(JOB_ID)
                return
            }
            // Re-schedule to keep the periodic window fresh after toggling settings.
            js.cancel(JOB_ID)
            val job = JobInfo.Builder(
                JOB_ID,
                ComponentName(context, MaintenanceJobService::class.java)
            )
                .setPeriodic(PERIOD_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            js.schedule(job)
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot schedule maintenance job", t)
        }
    }
}
