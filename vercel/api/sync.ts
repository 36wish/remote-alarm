import { handle, json, readJson, requireAuth } from "../lib/http.js";
import { getStore } from "../lib/store.js";
import { HttpError } from "../lib/types.js";
import type { Alarm } from "../lib/types.js";
import { mergeAndSave, sanitizeSynced } from "../lib/alarms.js";
import { isValidTimeZone } from "../lib/time.js";

/**
 * POST /api/sync: used by the Android app.
 * Body: {alarms: Alarm[] (tombstones included), timeZone?: "Pacific/Auckland"}
 * Returns every alarm the server knows (tombstones included); the newest edit of each wins.
 */
export const POST = handle(async (req) => {
  requireAuth(req);
  const body = await readJson(req);
  if (!Array.isArray(body.alarms)) throw new HttpError(400, "alarms must be a list.");
  if (body.alarms.length > 500) throw new HttpError(400, "Too many alarms.");
  const incoming = body.alarms.map(sanitizeSynced).filter((a): a is Alarm => a !== null);
  if (typeof body.timeZone === "string" && isValidTimeZone(body.timeZone)) {
    await getStore().setTimeZone(body.timeZone);
  }
  const alarms = await mergeAndSave(incoming);
  return json({ alarms, serverTime: Date.now() });
});
