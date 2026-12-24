package com.remotealarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.ZonedDateTime

/**
 * Keeps exactly one ringing system alarm set: the soonest alarm (or snooze). Uses setAlarmClock, which rings
 * on time even in Doze and shows the alarm icon in the status bar. Call [reschedule] after any change.
 */
object AlarmScheduler {
    const val EXTRA_ALARM_ID = "alarm_id"
    const val EXTRA_SNOOZE = "snooze"
    const val EXTRA_AT = "at"
    private const val REQUEST_FIRE = 1
    private const val REQUEST_SHOW = 2
    private const val REQUEST_MIDNIGHT = 3
    private const val REQUEST_UPCOMING = 4

    @Synchronized
    fun reschedule(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java)
        val now = ZonedDateTime.now()

        val upcoming = AlarmSchedule.upcoming(AlarmStore.all(app), AlarmStore.skips(app), now)
        val next = upcoming.firstOrNull()
        val snooze = AlarmStore.snooze(app)
        val nextAt = next?.second?.toInstant()?.toEpochMilli()

        val fire = firePendingIntent(app, null, false)
        when {
            snooze != null && (nextAt == null || snooze.second <= nextAt) ->
                setAlarmClock(app, am, snooze.second, firePendingIntent(app, snooze.first, true))
            next != null && nextAt != null ->
                setAlarmClock(app, am, nextAt, firePendingIntent(app, next.first.id, false))
            else -> am.cancel(fire)
        }

        scheduleUpcoming(app, am, UpcomingAlarm.refresh(app, upcoming, now))
        scheduleMidnightRefresh(app, am)
        NextAlarmWidget.updateAll(app)
    }

    private fun setAlarmClock(context: Context, am: AlarmManager, at: Long, operation: PendingIntent) {
        val show = PendingIntent.getActivity(
            context, REQUEST_SHOW, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), operation)
    }

    private fun firePendingIntent(context: Context, alarmId: String?, snooze: Boolean): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_FIRE
            if (alarmId != null) putExtra(EXTRA_ALARM_ID, alarmId)
            putExtra(EXTRA_SNOOZE, snooze)
        }
        return PendingIntent.getBroadcast(
            context, REQUEST_FIRE, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** Wakes the phone at [at] to show the next "Upcoming alarm" notification. */
    private fun scheduleUpcoming(context: Context, am: AlarmManager, at: Long?) {
        val pi = PendingIntent.getBroadcast(
            context, REQUEST_UPCOMING, Intent(context, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_UPCOMING),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (at == null) am.cancel(pi) else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    /** Refreshes the widget just after midnight, when "Today" and "Tomorrow" change. */
    private fun scheduleMidnightRefresh(context: Context, am: AlarmManager) {
        val at = ZonedDateTime.now().toLocalDate().plusDays(1).atStartOfDay(ZonedDateTime.now().zone)
            .plusMinutes(1).toInstant().toEpochMilli()
        val intent = Intent(context, BootReceiver::class.java).setAction(BootReceiver.ACTION_MIDNIGHT)
        val pi = PendingIntent.getBroadcast(
            context, REQUEST_MIDNIGHT, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        am.set(AlarmManager.RTC, at, pi)
    }
}
