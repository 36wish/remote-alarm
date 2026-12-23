package com.remotealarm

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Home-screen widget: the next alarm to ring (or a pending snooze), whichever day it is on. */
class NextAlarmWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, build(context)) }
    }

    companion object {
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, NextAlarmWidget::class.java))
            if (ids.isEmpty()) return
            val views = build(context)
            ids.forEach { manager.updateAppWidget(it, views) }
        }

        private fun build(context: Context): RemoteViews {
            val now = ZonedDateTime.now()
            val next = AlarmSchedule.next(AlarmStore.all(context), now)
            val snooze = AlarmStore.snooze(context)
                ?.let { (id, at) -> AlarmStore.get(context, id) to Instant.ofEpochMilli(at).atZone(now.zone) }
            val views = RemoteViews(context.packageName, R.layout.widget_next_alarm)

            // Same choice as AlarmScheduler: a pending snooze wins if it rings first.
            val snoozed = snooze != null && (next == null || !snooze.second.isAfter(next.second))
            val at = if (snoozed) snooze?.second else next?.second
            if (at != null) {
                val label = (if (snoozed) snooze?.first else next?.first)?.label.orEmpty()
                val title = if (snoozed) R.string.widget_snoozed else R.string.widget_next
                views.setTextViewText(R.id.widget_title, context.getString(title, dayName(context, at.toLocalDate(), now.toLocalDate())))
                views.setTextViewText(R.id.widget_time, AlarmSchedule.formatTime(context, at.hour, at.minute))
                views.setViewVisibility(R.id.widget_time, View.VISIBLE)
                views.setTextViewText(R.id.widget_detail, label)
                views.setViewVisibility(R.id.widget_detail, if (label.isBlank()) View.GONE else View.VISIBLE)
            } else {
                views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_name))
                views.setViewVisibility(R.id.widget_time, View.GONE)
                views.setTextViewText(R.id.widget_detail, context.getString(R.string.no_alarm_set))
                views.setViewVisibility(R.id.widget_detail, View.VISIBLE)
            }

            val open = PendingIntent.getActivity(
                context, 20, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_root, open)
            return views
        }

        /** "Today", "Tomorrow", a weekday within the coming week, or a date after that. */
        private fun dayName(context: Context, date: LocalDate, today: LocalDate): String = when {
            date == today -> context.getString(R.string.today)
            date == today.plusDays(1) -> context.getString(R.string.tomorrow)
            date.isBefore(today.plusDays(7)) -> date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
            else -> date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))
        }
    }
}
