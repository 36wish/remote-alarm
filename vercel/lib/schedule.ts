import type { Alarm } from "./types.js";
import { addDays, formatDate, isoWeekdayOf, parseDate, wallClock, zonedToUtc } from "./time.js";

/**
 * The next time (ms) this alarm will ring strictly after `now`, or null if it won't.
 * Mirrors AlarmSchedule.kt in the Android app.
 */
export function nextOccurrence(alarm: Alarm, now: number, tz: string): number | null {
  if (!alarm.enabled || alarm.deleted) return null;
  if (alarm.days.length === 0) {
    if (!alarm.date) return null;
    const d = parseDate(alarm.date);
    if (!d) return null;
    const t = zonedToUtc(d[0], d[1], d[2], alarm.hour, alarm.minute, tz);
    return t > now ? t : null;
  }
  const today = wallClock(now, tz);
  for (let i = 0; i <= 7; i++) {
    const [y, m, d] = addDays(today.year, today.month, today.day, i);
    if (!alarm.days.includes(isoWeekdayOf(y, m, d))) continue;
    const t = zonedToUtc(y, m, d, alarm.hour, alarm.minute, tz);
    if (t > now) return t;
  }
  return null;
}

/** For a one-off alarm with no date: today if the time is still ahead, otherwise tomorrow. */
export function nextDateFor(hour: number, minute: number, now: number, tz: string): string {
  const w = wallClock(now, tz);
  const todayAt = zonedToUtc(w.year, w.month, w.day, hour, minute, tz);
  if (todayAt > now) return formatDate(w.year, w.month, w.day);
  const [y, m, d] = addDays(w.year, w.month, w.day, 1);
  return formatDate(y, m, d);
}

/** The earliest alarm that rings on tomorrow's calendar date in `tz` (what the widget shows). */
export function tomorrowsAlarm(alarms: Alarm[], now: number, tz: string) {
  const w = wallClock(now, tz);
  const [y, m, d] = addDays(w.year, w.month, w.day, 1);
  const start = zonedToUtc(y, m, d, 0, 0, tz);
  const [y2, m2, d2] = addDays(y, m, d, 1);
  const end = zonedToUtc(y2, m2, d2, 0, 0, tz);
  let best: { alarm: Alarm; at: number } | null = null;
  for (const a of alarms) {
    const at = nextOccurrence(a, start - 1, tz);
    if (at !== null && at >= start && at < end && (!best || at < best.at)) best = { alarm: a, at };
  }
  return { date: formatDate(y, m, d), ...(best ? { alarm: best.alarm, at: best.at } : { alarm: null, at: null }) };
}
