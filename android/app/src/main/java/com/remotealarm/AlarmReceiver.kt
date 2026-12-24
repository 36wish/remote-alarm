package com.remotealarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** Woken by AlarmManager when an alarm is due (starts the ringing service) or coming up soon. */
class AlarmReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_FIRE = "com.remotealarm.FIRE"
        const val ACTION_UPCOMING = "com.remotealarm.UPCOMING"
        const val ACTION_DISMISS_UPCOMING = "com.remotealarm.DISMISS_UPCOMING"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_FIRE -> fire(context, intent)
            ACTION_UPCOMING -> AlarmScheduler.reschedule(context) // also shows the notification
            ACTION_DISMISS_UPCOMING -> {
                val id = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_ID) ?: return
                UpcomingAlarm.dismiss(context, id, intent.getLongExtra(AlarmScheduler.EXTRA_AT, 0L))
            }
        }
    }

    private fun fire(context: Context, intent: Intent) {
        val id = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_ID)
        val snooze = intent.getBooleanExtra(AlarmScheduler.EXTRA_SNOOZE, false)
        val alarm = id?.let { AlarmStore.get(context, it) }

        if (snooze) AlarmStore.setSnooze(context, null, 0)

        // The alarm may have been switched off or deleted (for example remotely) since it was scheduled.
        if (alarm == null || (!alarm.enabled && !snooze)) {
            AlarmScheduler.reschedule(context)
            return
        }

        // A one-off alarm switches itself off once it rings; the change syncs back to the server.
        if (!alarm.isRepeating && !snooze) {
            AlarmStore.upsert(context, alarm.copy(enabled = false, updatedAt = AlarmStore.bump(alarm.updatedAt)))
            SyncScheduler.syncNow(context)
        }

        ContextCompat.startForegroundService(
            context,
            Intent(context, AlarmService::class.java)
                .setAction(AlarmService.ACTION_RING)
                .putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id),
        )
        AlarmScheduler.reschedule(context)
    }
}
