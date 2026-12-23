import { handle, json, lastPathSegment, readJson, requireAuth } from "../../lib/http.js";
import { getStore } from "../../lib/store.js";
import { HttpError } from "../../lib/types.js";
import type { Alarm } from "../../lib/types.js";
import { applyUpdate, resolveTimeZone, withNext } from "../../lib/alarms.js";

async function load(req: Request): Promise<Alarm> {
  requireAuth(req);
  const id = lastPathSegment(req);
  const alarm = id ? await getStore().get(id) : null;
  if (!alarm || alarm.deleted) throw new HttpError(404, "No alarm with that id.");
  return alarm;
}

async function update(req: Request) {
  const existing = await load(req);
  const updated = await applyUpdate(existing, await readJson(req));
  await getStore().putMany([updated]);
  return json({ alarm: withNext(updated, Date.now(), await resolveTimeZone()) });
}

/** GET /api/alarms/:id */
export const GET = handle(async (req) => {
  const alarm = await load(req);
  return json({ alarm: withNext(alarm, Date.now(), await resolveTimeZone()) });
});

/** PATCH /api/alarms/:id: change only the fields you send, e.g. {"enabled":false}. */
export const PATCH = handle(update);

/** PUT /api/alarms/:id: same as PATCH (fields you leave out keep their values). */
export const PUT = handle(update);

/** DELETE /api/alarms/:id: the phone removes it on its next sync. */
export const DELETE = handle(async (req) => {
  const existing = await load(req);
  const tombstone: Alarm = { ...existing, deleted: true, enabled: false, updatedAt: Math.max(Date.now(), existing.updatedAt + 1) };
  await getStore().putMany([tombstone]);
  return json({ deleted: existing.id });
});
