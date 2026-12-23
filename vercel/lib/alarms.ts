import { randomUUID } from "node:crypto";
import type { Alarm } from "./types.js";
import { HttpError } from "./types.js";
import { getStore, TOMBSTONE_TTL_MS } from "./store.js";
import { isValidTimeZone, parseDate } from "./time.js";
import { nextDateFor, nextOccurrence } from "./schedule.js";

export const DEFAULT_TZ = "Pacific/Auckland";

/** The phone's time zone (reported on sync), else ALARM_TIMEZONE, else Pacific/Auckland. */
export async function resolveTimeZone(): Promise<string> {
  const stored = await getStore().getTimeZone();
  if (stored && isValidTimeZone(stored)) return stored;
  const env = process.env.ALARM_TIMEZONE;
  if (env && isValidTimeZone(env)) return env;
  return DEFAULT_TZ;
}

const DAY_NAMES: Record<string, number> = {
  mon: 1, monday: 1, tue: 2, tues: 2, tuesday: 2, wed: 3, wednesday: 3, thu: 4, thur: 4, thurs: 4,
  thursday: 4, fri: 5, friday: 5, sat: 6, saturday: 6, sun: 7, sunday: 7,
};

function parseDays(v: unknown): number[] {
  if (v === undefined || v === null) return [];
  if (typeof v === "string") {
    const s = v.trim().toLowerCase();
    if (s === "" || s === "once") return [];
    if (s === "daily" || s === "everyday") return [1, 2, 3, 4, 5, 6, 7];
    if (s === "weekdays") return [1, 2, 3, 4, 5];
    if (s === "weekends") return [6, 7];
    v = s.split(/[\s,]+/);
  }
  if (!Array.isArray(v)) throw new HttpError(400, "days must be a list such as [1,2,3] or [\"mon\",\"tue\"].");
  const out = new Set<number>();
  for (const d of v) {
    const n = typeof d === "number" ? d : DAY_NAMES[String(d).toLowerCase()] ?? Number(d);
    if (!Number.isInteger(n) || n < 1 || n > 7) throw new HttpError(400, `Invalid day: ${JSON.stringify(d)} (use 1=Mon ... 7=Sun).`);
    out.add(n);
  }
  return [...out].sort((a, b) => a - b);
}

function parseTime(body: Record<string, unknown>): { hour: number; minute: number } | null {
  if (typeof body.time === "string") {
    const m = /^(\d{1,2}):(\d{2})$/.exec(body.time.trim());
    if (!m) throw new HttpError(400, "time must look like \"07:30\".");
    return checkTime(Number(m[1]), Number(m[2]));
  }
  if (body.hour !== undefined || body.minute !== undefined) {
    return checkTime(Number(body.hour ?? 0), Number(body.minute ?? 0));
  }
  return null;
}

function checkTime(hour: number, minute: number) {
  if (!Number.isInteger(hour) || hour < 0 || hour > 23) throw new HttpError(400, "hour must be 0-23.");
  if (!Number.isInteger(minute) || minute < 0 || minute > 59) throw new HttpError(400, "minute must be 0-59.");
  return { hour, minute };
}

function parseDateField(v: unknown): string | null {
  if (v === undefined || v === null || v === "") return null;
  if (typeof v !== "string" || !parseDate(v)) throw new HttpError(400, "date must look like \"2026-12-24\".");
  return v;
}

/** Builds a new alarm from an API request body. */
export async function createFromBody(body: Record<string, unknown>, now = Date.now()): Promise<Alarm> {
  if (body.id !== undefined && (typeof body.id !== "string" || !/^[A-Za-z0-9_-]{1,100}$/.test(body.id))) {
    throw new HttpError(400, "id must be 1-100 letters, digits, '-' or '_'.");
  }
  const t = parseTime(body);
  if (!t) throw new HttpError(400, "Give a time, e.g. {\"time\":\"07:30\"} or {\"hour\":7,\"minute\":30}.");
  const days = parseDays(body.days);
  let date = days.length ? null : parseDateField(body.date);
  if (!days.length && !date) date = nextDateFor(t.hour, t.minute, now, await resolveTimeZone());
  return {
    id: typeof body.id === "string" && body.id ? body.id : randomUUID(),
    hour: t.hour,
    minute: t.minute,
    days,
    date,
    enabled: body.enabled === undefined ? true : Boolean(body.enabled),
    label: typeof body.label === "string" ? body.label.slice(0, 100) : "",
    updatedAt: now,
    deleted: false,
  };
}

/** Applies a partial update (PATCH) or full update (PUT) to an existing alarm. */
export async function applyUpdate(existing: Alarm, body: Record<string, unknown>, now = Date.now()): Promise<Alarm> {
  const next: Alarm = { ...existing, updatedAt: Math.max(now, existing.updatedAt + 1), deleted: false };
  const t = parseTime(body);
  if (t) Object.assign(next, t);
  if (body.days !== undefined) next.days = parseDays(body.days);
  if (body.date !== undefined) next.date = parseDateField(body.date);
  if (body.label !== undefined) next.label = String(body.label ?? "").slice(0, 100);
  if (body.enabled !== undefined) next.enabled = Boolean(body.enabled);
  if (next.days.length) next.date = null;
  // A one-off alarm that is switched on or re-timed without a date rings at the next matching time.
  const tz = await resolveTimeZone();
  if (!next.days.length && next.enabled && body.date === undefined && nextOccurrence(next, now, tz) === null) {
    next.date = nextDateFor(next.hour, next.minute, now, tz);
  }
  return next;
}

/** Validates an alarm sent by the phone during sync. Returns null for anything malformed. */
export function sanitizeSynced(v: unknown): Alarm | null {
  if (!v || typeof v !== "object") return null;
  const o = v as Record<string, unknown>;
  try {
    if (typeof o.id !== "string" || !o.id || o.id.length > 100) return null;
    const { hour, minute } = checkTime(Number(o.hour), Number(o.minute));
    const updatedAt = Number(o.updatedAt);
    if (!Number.isFinite(updatedAt)) return null;
    const days = parseDays(o.days ?? []);
    return {
      id: o.id,
      hour,
      minute,
      days,
      date: days.length ? null : parseDateField(o.date),
      enabled: Boolean(o.enabled),
      label: typeof o.label === "string" ? o.label.slice(0, 100) : "",
      updatedAt,
      deleted: Boolean(o.deleted),
    };
  } catch {
    return null;
  }
}

/** Newest edit wins. On a tie, a delete wins so it isn't undone. */
export function newer(a: Alarm, b: Alarm): Alarm {
  if (a.updatedAt !== b.updatedAt) return a.updatedAt > b.updatedAt ? a : b;
  return a.deleted ? a : b;
}

/** Merges the phone's alarms into the store and returns everything (tombstones included). */
export async function mergeAndSave(incoming: Alarm[], now = Date.now()): Promise<Alarm[]> {
  const store = getStore();
  const current = new Map((await store.all()).map((a) => [a.id, a]));
  const changed: Alarm[] = [];
  for (const a of incoming) {
    const have = current.get(a.id);
    const winner = have ? newer(a, have) : a;
    if (winner !== have) {
      current.set(a.id, winner);
      changed.push(winner);
    }
  }
  await store.putMany(changed);
  const expired = [...current.values()].filter((a) => a.deleted && now - a.updatedAt > TOMBSTONE_TTL_MS);
  await store.removeMany(expired.map((a) => a.id));
  for (const a of expired) current.delete(a.id);
  return [...current.values()];
}

/** Alarms for API output: no tombstones, sorted by time of day, with the next ring time added. */
export async function present(alarms: Alarm[], now = Date.now()) {
  const tz = await resolveTimeZone();
  return alarms
    .filter((a) => !a.deleted)
    .sort((a, b) => a.hour * 60 + a.minute - (b.hour * 60 + b.minute))
    .map((a) => withNext(a, now, tz));
}

export function withNext(a: Alarm, now: number, tz: string) {
  const at = nextOccurrence(a, now, tz);
  return { ...a, nextRingAt: at === null ? null : new Date(at).toISOString() };
}
