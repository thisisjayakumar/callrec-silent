package com.callrec.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.Executors

class AutoDelete : JobService() {

    private val executor = Executors.newSingleThreadExecutor()

    override fun onStartJob(params: JobParameters?): Boolean {
        executor.execute {
            runSweep(applicationContext)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }

    companion object {
        private const val JOB_ID = 4001
        private const val ONE_DAY_MS = 24L * 60L * 60L * 1000L

        fun cutoffEpochMs(nowMs: Long, days: Int): Long {
            return nowMs - days.toLong() * ONE_DAY_MS
        }

        fun runSweep(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
            val app = context.applicationContext as? CallRecApp
            val prefs = app?.prefs ?: CallRecApp.Prefs(
                context.getSharedPreferences("callrec_prefs", Context.MODE_PRIVATE)
            )
            val days = prefs.autoDeleteDays
            if (days <= 0) return 0

            val store = app?.store ?: Store(context.applicationContext)
            val expired = store.olderThan(cutoffEpochMs(nowMs, days))
            var deleted = 0
            for (rec in expired) {
                if (store.delete(rec.id)) deleted++
            }
            return deleted
        }

        fun syncSchedule(context: Context) {
            val app = context.applicationContext as? CallRecApp
            val prefs = app?.prefs ?: CallRecApp.Prefs(
                context.getSharedPreferences("callrec_prefs", Context.MODE_PRIVATE)
            )
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            if (prefs.autoDeleteDays <= 0) {
                js.cancel(JOB_ID)
                return
            }
            if (js.getPendingJob(JOB_ID) != null) return

            val info = JobInfo.Builder(JOB_ID, ComponentName(context, AutoDelete::class.java))
                .setRequiresDeviceIdle(true)
                .setPersisted(true)
                .setPeriodic(ONE_DAY_MS)
                .build()
            js.schedule(info)
        }
    }
}
