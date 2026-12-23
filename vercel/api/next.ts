import { handle, json, requireAuth } from "../lib/http.js";
import { getStore } from "../lib/store.js";
import { resolveTimeZone, withNext } from "../lib/alarms.js";
import { nextOccurrence, tomorrowsAlarm } from "../lib/schedule.js";

/** GET /api/next: the next alarm to ring, and tomorrow's first alarm (what the widget shows). */
export const GET = handle(async (req) => {
  requireAuth(req);
  const now = Date.now();
  const tz = await resolveTimeZone();
  const alarms = (await getStore().all()).filter((a) => !a.deleted);
  let next: { alarm: (typeof alarms)[number]; at: number } | null = null;
  for (const a of alarms) {
    const at = nextOccurrence(a, now, tz);
    if (at !== null && (!next || at < next.at)) next = { alarm: a, at };
  }
  const tomorrow = tomorrowsAlarm(alarms, now, tz);
  return json({
    timeZone: tz,
    next: next ? withNext(next.alarm, now, tz) : null,
    tomorrow: {
      date: tomorrow.date,
      alarm: tomorrow.alarm ? withNext(tomorrow.alarm, now, tz) : null,
      ringsAt: tomorrow.at === null ? null : new Date(tomorrow.at).toISOString(),
    },
  });
});
