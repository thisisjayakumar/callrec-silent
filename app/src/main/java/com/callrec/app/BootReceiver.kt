package com.callrec.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.Executors

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        CallTracker.ensureRegistered(context)
        val pending = goAsync()
        Executors.newSingleThreadExecutor().execute {
            try {
                RecorderService.recoverOrphanedRecordings(context)
                AutoDelete.runSweep(context)
                AutoDelete.syncSchedule(context)
            } finally {
                pending.finish()
            }
        }
    }
}
