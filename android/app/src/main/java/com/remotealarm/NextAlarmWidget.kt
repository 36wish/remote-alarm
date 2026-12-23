package com.remotealarm

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Home-screen widget: tomorrow's first alarm, or "No alarm tomorrow" with the next one after that. */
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
            val alarms = AlarmStore.all(context)
            val tomorrow = now.toLocalDate().plusDays(1)
            val dayName = tomorrow.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
            val views = RemoteViews(context.packageName, R.layout.widget_next_alarm)

            views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_tomorrow, dayName))
            val hit = AlarmSchedule.tomorrows(alarms, now)
            if (hit != null) {
                views.setTextViewText(R.id.widget_time, AlarmSchedule.formatTime(context, hit.first.hour, hit.first.minute))
                views.setViewVisibility(R.id.widget_time, View.VISIBLE)
                views.setTextViewText(R.id.widget_detail, hit.first.label)
                views.setViewVisibility(R.id.widget_detail, if (hit.first.label.isBlank()) View.GONE else View.VISIBLE)
            } else {
                views.setViewVisibility(R.id.widget_time, View.GONE)
                val next = AlarmSchedule.next(alarms, now)
                val text = if (next == null) {
                    context.getString(R.string.widget_none)
                } else {
                    context.getString(
                        R.string.widget_none_next,
                        next.second.format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault())),
                        AlarmSchedule.formatTime(context, next.first.hour, next.first.minute),
                    )
                }
                views.setTextViewText(R.id.widget_detail, text)
                views.setViewVisibility(R.id.widget_detail, View.VISIBLE)
            }

            val open = PendingIntent.getActivity(
                context, 20, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_root, open)
            return views
        }
    }
}
