import { test, beforeEach } from "node:test";
import assert from "node:assert/strict";
import { MemoryStore, setStore } from "../lib/store.js";
import * as alarms from "../api/alarms/index.js";
import * as one from "../api/alarms/[id].js";
import * as sync from "../api/sync.js";
import * as next from "../api/next.js";
import * as health from "../api/health.js";
import { nextOccurrence, tomorrowsAlarm } from "../lib/schedule.js";
import { zonedToUtc } from "../lib/time.js";
import type { Alarm } from "../lib/types.js";

const TOKEN = "test-token";
process.env.ALARM_API_TOKEN = TOKEN;
const BASE = "https://example.test";

function req(method: string, path: string, body?: unknown, token: string | null = TOKEN) {
  const headers: Record<string, string> = { "content-type": "application/json" };
  if (token) headers.authorization = `Bearer ${token}`;
  return new Request(BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
}

beforeEach(() => setStore(new MemoryStore()));

test("health needs no token", async () => {
  const r = await health.GET(new Request(BASE + "/api/health"));
  assert.equal(r.status, 200);
  assert.equal((await r.json()).ok, true);
});

test("rejects a missing or wrong token", async () => {
  assert.equal((await alarms.GET(req("GET", "/api/alarms", undefined, null))).status, 401);
  assert.equal((await alarms.GET(req("GET", "/api/alarms", undefined, "nope"))).status, 401);
});

test("create, list, patch and delete", async () => {
  const c = await alarms.POST(req("POST", "/api/alarms", { time: "07:30", days: "weekdays", label: "Work" }));
  assert.equal(c.status, 201);
  const { alarm } = await c.json();
  assert.deepEqual(alarm.days, [1, 2, 3, 4, 5]);
  assert.equal(alarm.hour, 7);
  assert.ok(alarm.nextRingAt);

  const list = await (await alarms.GET(req("GET", "/api/alarms"))).json();
  assert.equal(list.alarms.length, 1);

  const p = await one.PATCH(req("PATCH", `/api/alarms/${alarm.id}`, { enabled: false }));
  const patched = (await p.json()).alarm;
  assert.equal(patched.enabled, false);
  assert.equal(patched.nextRingAt, null);
  assert.ok(patched.updatedAt > alarm.updatedAt);

  assert.equal((await one.DELETE(req("DELETE", `/api/alarms/${alarm.id}`))).status, 200);
  assert.equal((await one.GET(req("GET", `/api/alarms/${alarm.id}`))).status, 404);
  const after = await (await alarms.GET(req("GET", "/api/alarms"))).json();
  assert.equal(after.alarms.length, 0);
});

test("one-off alarm without a date gets the next matching date", async () => {
  const c = await alarms.POST(req("POST", "/api/alarms", { hour: 6, minute: 0 }));
  const { alarm } = await c.json();
  assert.deepEqual(alarm.days, []);
  assert.match(alarm.date, /^\d{4}-\d{2}-\d{2}$/);
  assert.ok(new Date(alarm.nextRingAt).getTime() > Date.now());
});

test("validation errors are 400", async () => {
  assert.equal((await alarms.POST(req("POST", "/api/alarms", { time: "25:00" }))).status, 400);
  assert.equal((await alarms.POST(req("POST", "/api/alarms", { label: "no time" }))).status, 400);
  assert.equal((await alarms.POST(req("POST", "/api/alarms", { time: "07:00", days: ["funday"] }))).status, 400);
});

test("sync: newest edit wins and deletes travel both ways", async () => {
  const c = await alarms.POST(req("POST", "/api/alarms", { time: "08:00", days: [6, 7] }));
  const remote = (await c.json()).alarm as Alarm;

  const phoneOnly: Alarm = { id: "phone-1", hour: 9, minute: 15, days: [], date: "2099-01-01", enabled: true, label: "", updatedAt: 1000, deleted: false };
  const staleCopy: Alarm = { ...remote, hour: 5, updatedAt: remote.updatedAt - 10 };
  const r1 = await sync.POST(req("POST", "/api/sync", { alarms: [phoneOnly, staleCopy], timeZone: "Europe/London" }));
  const merged: Alarm[] = (await r1.json()).alarms;
  assert.equal(merged.length, 2);
  assert.equal(merged.find((a) => a.id === remote.id)!.hour, 8, "server copy was newer");

  const del: Alarm = { ...phoneOnly, deleted: true, updatedAt: Date.now() };
  const r2 = await sync.POST(req("POST", "/api/sync", { alarms: [del] }));
  assert.equal((await r2.json()).alarms.find((a: Alarm) => a.id === "phone-1").deleted, true);
  const list = await (await alarms.GET(req("GET", "/api/alarms"))).json();
  assert.equal(list.alarms.length, 1);
  assert.equal(list.timeZone, "Europe/London");
});

test("next and tomorrow", async () => {
  await alarms.POST(req("POST", "/api/alarms", { time: "07:00", days: "daily" }));
  const r = await (await next.GET(req("GET", "/api/next"))).json();
  assert.ok(r.next);
  assert.equal(r.tomorrow.alarm.hour, 7);
  assert.ok(r.tomorrow.ringsAt);
});

test("schedule math across DST and weekdays", () => {
  const tz = "Pacific/Auckland";
  // Wed 2026-12-23 10:00 in Auckland
  const now = zonedToUtc(2026, 12, 23, 10, 0, tz);
  const a: Alarm = { id: "x", hour: 7, minute: 0, days: [1], date: null, enabled: true, label: "", updatedAt: 0, deleted: false };
  assert.equal(nextOccurrence(a, now, tz), zonedToUtc(2026, 12, 28, 7, 0, tz)); // next Monday
  const t = tomorrowsAlarm([{ ...a, days: [4] }], now, tz);
  assert.equal(t.date, "2026-12-24");
  assert.equal(t.at, zonedToUtc(2026, 12, 24, 7, 0, tz));
  // NZ DST ends 2027-04-04 03:00 -> 02:00. 07:00 local on 04-04 is UTC+12.
  assert.equal(zonedToUtc(2027, 4, 4, 7, 0, tz), Date.UTC(2027, 3, 3, 19, 0));
  assert.equal(zonedToUtc(2026, 12, 24, 7, 0, tz), Date.UTC(2026, 11, 23, 18, 0));
});
