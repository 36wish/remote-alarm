package com.remotealarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Re-arms the alarm after a reboot, an app update or a clock change, and refreshes at midnight. */
class BootReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_MIDNIGHT = "com.remotealarm.MIDNIGHT"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            ACTION_MIDNIGHT -> {
                AlarmScheduler.reschedule(context)
                SyncScheduler.ensurePeriodic(context)
                if (intent.action != ACTION_MIDNIGHT) SyncScheduler.syncNow(context)
            }
        }
    }
}
