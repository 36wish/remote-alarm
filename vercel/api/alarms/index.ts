import { handle, json, readJson, requireAuth } from "../../lib/http.js";
import { getStore } from "../../lib/store.js";
import { HttpError } from "../../lib/types.js";
import { createFromBody, present, resolveTimeZone, withNext } from "../../lib/alarms.js";

/** GET /api/alarms: every alarm, with its next ring time. */
export const GET = handle(async (req) => {
  requireAuth(req);
  const alarms = await present(await getStore().all());
  return json({ timeZone: await resolveTimeZone(), alarms });
});

/** POST /api/alarms: create an alarm. Body: {time:"07:30", days?, date?, label?, enabled?} */
export const POST = handle(async (req) => {
  requireAuth(req);
  const body = await readJson(req);
  const store = getStore();
  const alarm = await createFromBody(body);
  const existing = await store.get(alarm.id);
  if (existing && !existing.deleted) throw new HttpError(409, `An alarm with id ${alarm.id} already exists.`);
  await store.putMany([alarm]);
  return json({ alarm: withNext(alarm, Date.now(), await resolveTimeZone()) }, 201);
});
