package com.remotealarm

import android.content.Context
import android.text.format.DateFormat
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Works out when alarms ring. Mirrors vercel/lib/schedule.ts. */
object AlarmSchedule {

    /** The next time this alarm rings strictly after [now], or null. */
    fun nextOccurrence(alarm: Alarm, now: ZonedDateTime = ZonedDateTime.now()): ZonedDateTime? {
        if (!alarm.enabled || alarm.deleted) return null
        val time = LocalTime.of(alarm.hour, alarm.minute)
        if (!alarm.isRepeating) {
            val date = alarm.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
            val at = ZonedDateTime.of(date, time, now.zone)
            return if (at.isAfter(now)) at else null
        }
        for (i in 0..7) {
            val day = now.toLocalDate().plusDays(i.toLong())
            if (day.dayOfWeek.value !in alarm.days) continue
            val at = ZonedDateTime.of(day, time, now.zone)
            if (at.isAfter(now)) return at
        }
        return null
    }

    /**
     * Every alarm that will ring, with its next time, soonest first. [skips] (see [AlarmStore.skips]) holds
     * rings that were dismissed early; those alarms move on to the ring after.
     */
    fun upcoming(
        alarms: List<Alarm>,
        skips: Map<String, Long>,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): List<Pair<Alarm, ZonedDateTime>> = alarms.mapNotNull { a ->
        val skipped = skips[a.id]?.let { Instant.ofEpochMilli(it).atZone(now.zone) }
        val after = if (skipped != null && skipped.isAfter(now)) skipped else now
        nextOccurrence(a, after)?.let { a to it }
    }.sortedBy { it.second }

    /** The soonest alarm to ring, with its time. */
    fun next(context: Context, now: ZonedDateTime = ZonedDateTime.now()): Pair<Alarm, ZonedDateTime>? =
        upcoming(AlarmStore.all(context), AlarmStore.skips(context), now).firstOrNull()

    /** For a one-off alarm: today if the time is still ahead, otherwise tomorrow. */
    fun nextDateFor(hour: Int, minute: Int, now: ZonedDateTime = ZonedDateTime.now()): String {
        val today = ZonedDateTime.of(now.toLocalDate(), LocalTime.of(hour, minute), now.zone)
        val date = if (today.isAfter(now)) now.toLocalDate() else now.toLocalDate().plusDays(1)
        return date.toString()
    }

    fun formatTime(context: Context, hour: Int, minute: Int): String {
        val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"
        return LocalTime.of(hour, minute).format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
    }

    fun describeDays(context: Context, alarm: Alarm): String {
        val d = alarm.days
        return when {
            d.size == 7 -> context.getString(R.string.every_day)
            d == listOf(1, 2, 3, 4, 5) -> context.getString(R.string.weekdays)
            d == listOf(6, 7) -> context.getString(R.string.weekends)
            d.isNotEmpty() -> d.joinToString(", ") { DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
            alarm.date != null -> {
                val date = runCatching { LocalDate.parse(alarm.date) }.getOrNull()
                val today = LocalDate.now(ZoneId.systemDefault())
                when (date) {
                    null -> context.getString(R.string.once)
                    today -> context.getString(R.string.once_today)
                    today.plusDays(1) -> context.getString(R.string.once_tomorrow)
                    else -> context.getString(
                        R.string.once_on,
                        date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())),
                    )
                }
            }
            else -> context.getString(R.string.once)
        }
    }

    /** "in 7 h 30 min" style text. */
    fun describeUntil(context: Context, at: ZonedDateTime, now: ZonedDateTime = ZonedDateTime.now()): String {
        val minutes = maxOf(1L, java.time.Duration.between(now, at).toMinutes() + 1)
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h >= 24 -> context.getString(R.string.in_days, h / 24, h % 24)
            h > 0 -> context.getString(R.string.in_hours, h, m)
            else -> context.getString(R.string.in_minutes, m)
        }
    }
}
