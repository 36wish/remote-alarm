package com.remotealarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import java.time.ZonedDateTime

/** The silent "Upcoming alarm" notification, shown shortly before an alarm with a button to dismiss it early. */
object UpcomingAlarm {
    const val LEAD_MINUTES = 15L
    private const val CHANNEL_ID = "upcoming_alarm"
    private const val NOTIFICATION_ID = 43

    fun createChannel(context: Context) {
        // High importance so it pops up, but silent so it doesn't wake anyone before the alarm does.
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.upcoming_alarm), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    /**
     * Shows a notification for each alarm that is now due within [LEAD_MINUTES] and removes any that no longer apply.
     * Returns when to call this again (epoch ms), or null if no alarm is coming.
     */
    fun refresh(context: Context, upcoming: List<Pair<Alarm, ZonedDateTime>>, now: ZonedDateTime): Long? {
        val nm = context.getSystemService(NotificationManager::class.java)
        val (due, later) = upcoming.partition { !it.second.minusMinutes(LEAD_MINUTES).isAfter(now) }

        val dueIds = due.map { it.first.id }.toSet()
        nm.activeNotifications
            .filter { it.id == NOTIFICATION_ID && it.tag !in dueIds }
            .forEach { nm.cancel(it.tag, NOTIFICATION_ID) }

        // Each ring is announced once per version of the alarm, so a notification that was swiped away stays away.
        val announced = AlarmStore.announced(context)
        val keys = due.associate { (alarm, at) -> alarm.id to "${at.toInstant().toEpochMilli()}/${alarm.updatedAt}" }
        for ((alarm, at) in due) {
            if (announced[alarm.id] != keys[alarm.id]) nm.notify(alarm.id, NOTIFICATION_ID, build(context, alarm, at, now))
        }
        if (announced != keys) AlarmStore.setAnnounced(context, keys)

        return later.minOfOrNull { it.second.minusMinutes(LEAD_MINUTES).toInstant().toEpochMilli() }
    }

    private fun build(context: Context, alarm: Alarm, at: ZonedDateTime, now: ZonedDateTime): Notification {
        val atMs = at.toInstant().toEpochMilli()
        val open = PendingIntent.getActivity(
            context, 30, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // The data makes each alarm's intent distinct; extras alone would not.
        val dismiss = PendingIntent.getBroadcast(
            context, 31,
            Intent(context, AlarmReceiver::class.java)
                .setAction(AlarmReceiver.ACTION_DISMISS_UPCOMING)
                .setData(Uri.fromParts("alarm", alarm.id, null))
                .putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
                .putExtra(AlarmScheduler.EXTRA_AT, atMs),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val time = AlarmSchedule.formatTime(context, alarm.hour, alarm.minute)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(context.getString(R.string.upcoming_alarm))
            .setContentText(listOf(time, alarm.label).filter { it.isNotBlank() }.joinToString(" · "))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setShowWhen(false)
            .setTimeoutAfter(maxOf(1L, atMs - now.toInstant().toEpochMilli()))
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.dismiss_alarm), dismiss)
            .build()
    }

    /** Called from the notification's button: stops the ring at [atMs] and nothing after it. */
    fun dismiss(context: Context, alarmId: String, atMs: Long) {
        val alarm = AlarmStore.get(context, alarmId)
        val next = alarm?.let { AlarmSchedule.upcoming(listOf(it), AlarmStore.skips(context)).firstOrNull() }
        // Ignore a stale button: the alarm has already rung, or was changed since.
        if (alarm != null && next?.second?.toInstant()?.toEpochMilli() == atMs) {
            if (alarm.isRepeating) {
                AlarmStore.skip(context, alarm, atMs)
            } else {
                AlarmStore.upsert(context, alarm.copy(enabled = false, updatedAt = AlarmStore.bump(alarm.updatedAt)))
                SyncScheduler.syncNow(context)
            }
        }
        AlarmScheduler.reschedule(context)
    }
}
