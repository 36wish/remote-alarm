# Remote Alarm

An Android alarm clock you can set on the phone or from anywhere through a small API on Vercel.

```
remote-alarm/
├── android/                  Android app (Kotlin, targets Android 10 / API 29, runs on Android 8.0+)
├── vercel/                   Vercel API + a simple web page for setting alarms from a browser
└── .github/workflows/build.yml   Builds and releases the APK, and tests the API
```

## How it works

- The phone keeps its own copy of the alarms, so alarms ring even with no internet.
- The phone syncs with the server every 15 minutes (Android's shortest background interval), whenever you
  open the app, after every change you make on the phone, after an alarm rings, and after a reboot.
- Each alarm has an `updatedAt` timestamp. When the phone and the server both changed the same alarm,
  the newest edit wins. Deletes are kept as "tombstones" for 30 days so they reach the other side.
- The server remembers the phone's time zone (sent on every sync), so `07:00` means 7 am on the phone.

### Choices made

| Area | Choice |
|---|---|
| App language | Kotlin, classic Views + Material 3, no Compose (smaller build, fewer moving parts) |
| SDK levels | `targetSdk 29` (Android 10) as asked, `minSdk 26`, `compileSdk 34` (needed by the AndroidX libraries) |
| Ringing | `AlarmManager.setAlarmClock` (exact, works in Doze, shows the alarm icon), a foreground service plays the default alarm sound on the alarm audio stream and vibrates, and a full-screen notification shows a ring screen over the lock screen with Snooze / Dismiss. Rings for up to 10 minutes. |
| Upcoming alarm | A silent pop-up notification 15 minutes before an alarm, with **Dismiss alarm**. That switches a one-off alarm off; a repeating alarm skips just that one ring and stays on. Swiping the notification away changes nothing. |
| Phone storage | SharedPreferences with JSON (a handful of alarms doesn't need a database) |
| Sync | WorkManager: periodic 15-minute job plus one-off syncs; plain `HttpURLConnection`, no extra libraries |
| Widget | The next alarm to ring, whichever day it is on: "Next alarm · Today / Tomorrow / Saturday", the time and the label. Shows a pending snooze if that rings first, or "No alarm set". Refreshes after every change and just after midnight. Tap opens the app. |
| Server | Vercel Node functions (TypeScript, Web `Request`/`Response` handlers), no framework |
| Server storage | Upstash Redis (Vercel Marketplace; legacy Vercel KV variables also work), one hash of alarms |
| Auth | One shared secret, sent as `Authorization: Bearer <token>`, compared in constant time |

## 1. Deploy the API to Vercel

The repo is set up for Vercel's Git integration: import it once and every push to `main` redeploys.

1. At vercel.com/new, import the GitHub repo `remote-alarm`.
2. Set **Root Directory** to `vercel`. Leave the framework preset as **Other** and the build settings empty.
3. Under **Environment Variables** add `ALARM_API_TOKEN` with a long random value
   (for example from `openssl rand -hex 32`). Keep it somewhere safe: the app and any AI agent need it.
4. Click **Deploy**.
5. In the new project open **Storage → Create Database → Upstash for Redis**, pick the free plan and connect
   it to the project. This adds the `KV_REST_API_URL` / `KV_REST_API_TOKEN` (or `UPSTASH_REDIS_REST_*`)
   variables.
6. Open **Deployments**, and **Redeploy** the latest one so it picks up the storage variables.
7. Check `https://<your-project>.vercel.app/api/health`: you want `"storage":"redis"` and
   `"tokenConfigured":true`.

Optional: `ALARM_TIMEZONE` (default `Pacific/Auckland`) is only used until the phone first syncs.

The web remote is at `https://<your-project>.vercel.app/`. Paste the token once; the browser keeps it.

### Local development

```bash
cd vercel
npm install
npm run typecheck
npm test                         # in-memory store, no Redis needed
```

## 2. API reference (for people and AI agents)

This section is written so an AI agent (or a script) can use the API without reading the code.

### Essentials

| | |
|---|---|
| Base URL | `https://<your-project>.vercel.app` (no trailing slash) |
| Auth | Every endpoint except `/api/health` needs the header `Authorization: Bearer <ALARM_API_TOKEN>` |
| Format | JSON in and out. Send `Content-Type: application/json` with every request body. |
| Times | `hour`/`minute` are wall-clock time **in the phone's time zone** (returned as `timeZone` by `GET /api/alarms` and `GET /api/next`). `nextRingAt`, `ringsAt` and `serverTime` are absolute times (ISO 8601 UTC strings, or ms since epoch for `serverTime`). |
| Latency | A change made through the API reaches the phone on its next sync: within about 15 minutes, or at once if the app is opened. Don't create an alarm that must ring sooner than that and assume the phone has it. |
| Caching | Responses are never cached (`Cache-Control: no-store`). |

### The Alarm object

| Field | Type | Meaning |
|---|---|---|
| `id` | string | Unique id (UUID when the server or phone made it). |
| `hour` | integer 0-23 | Hour, phone's local time. |
| `minute` | integer 0-59 | Minute. |
| `days` | integer[] | Repeat days, ISO numbering: 1 = Monday ... 7 = Sunday, sorted, no duplicates. `[]` means a one-off alarm. |
| `date` | string \| null | `YYYY-MM-DD`. Only for one-off alarms (the day it rings); always `null` when `days` is not empty. |
| `enabled` | boolean | `false` = kept but switched off. One-off alarms switch themselves off after ringing. |
| `label` | string | Up to 100 characters, may be empty. |
| `updatedAt` | integer | Last change, ms since epoch. Newest edit wins when phone and server disagree. |
| `deleted` | boolean | Only ever `true` in `/api/sync` responses (deleted alarms are hidden everywhere else). |
| `nextRingAt` | string \| null | Added in API responses (not stored): next time it will ring, ISO 8601 UTC, or `null` if switched off or in the past. |

### Input fields (POST and PATCH)

| Field | Accepted values |
|---|---|
| `time` | `"HH:MM"` 24-hour, e.g. `"06:45"`. Alternative to `hour` + `minute`. |
| `hour`, `minute` | Integers. If only one is given on create, the other defaults to 0. |
| `days` | `[1,2,3]`, `["mon","wed"]` (mon, tue, wed, thu, fri, sat, sun or full names, any case), a string such as `"mon,fri"`, or one of `"daily"`, `"weekdays"`, `"weekends"`, `"once"`. Empty or missing = one-off. |
| `date` | `"YYYY-MM-DD"` or `null`. Ignored when `days` is not empty. |
| `label` | String, cut to 100 characters. |
| `enabled` | Boolean. Default `true` on create. |
| `id` | Create only, optional: 1-100 of `A-Z a-z 0-9 - _`. Choose your own id to make retries safe (a repeat gets 409 instead of a duplicate). |

A one-off alarm created or switched on without a `date` gets the next date its time comes round in the
phone's time zone: today if the time is still ahead, otherwise tomorrow.

### Endpoints

#### `GET /api/health` (no auth)

Shows whether the server is set up. Response `200`:

```json
{ "ok": true, "storage": "redis", "tokenConfigured": true, "time": "2026-12-23T20:30:00.000Z" }
```

`storage` is `"redis"` when working, `"none"` if no database is connected (every other endpoint then returns 500).

#### `GET /api/alarms`

All alarms, sorted by time of day. Response `200`:

```json
{
  "timeZone": "Pacific/Auckland",
  "alarms": [
    { "id": "3f1c…", "hour": 6, "minute": 45, "days": [1,2,3,4,5], "date": null, "enabled": true,
      "label": "Work", "updatedAt": 1766521800000, "deleted": false, "nextRingAt": "2026-12-23T17:45:00.000Z" }
  ]
}
```

#### `POST /api/alarms`

Creates an alarm. Needs `time` (or `hour`/`minute`); other input fields optional. Response `201`:
`{ "alarm": Alarm }`. Errors: `400` invalid input, `409` id already used.

#### `GET /api/alarms/{id}`

Response `200`: `{ "alarm": Alarm }`. `404` if there is no such alarm (or it was deleted).

#### `PATCH /api/alarms/{id}` (and `PUT`, which behaves the same)

Changes only the fields you send; the rest keep their values. Response `200`: `{ "alarm": Alarm }`.
Errors: `400`, `404`. Notes:
- `{"enabled": false}` switches it off; `{"enabled": true}` switches it on (a one-off alarm whose date has passed moves to the next matching date).
- Sending `days` with values turns it into a repeating alarm and clears `date`; sending `"days": []` makes it one-off.

#### `DELETE /api/alarms/{id}`

Response `200`: `{ "deleted": "<id>" }`. `404` if there is no such alarm. The phone removes it on its next sync.

#### `GET /api/next`

The next alarm to ring, and the first alarm on tomorrow's date. Response `200`:

```json
{
  "timeZone": "Pacific/Auckland",
  "next": { "id": "3f1c…", "hour": 6, "minute": 45, "days": [1,2,3,4,5], "date": null, "enabled": true,
            "label": "Work", "updatedAt": 1766521800000, "deleted": false, "nextRingAt": "2026-12-23T17:45:00.000Z" },
  "tomorrow": { "date": "2026-12-24", "alarm": { "…": "same Alarm object as next" }, "ringsAt": "2026-12-23T17:45:00.000Z" }
}
```

`next` is `null` when nothing will ring. `tomorrow.alarm` and `tomorrow.ringsAt` are `null` when nothing rings on that date.

#### `POST /api/sync` (used by the phone app)

Body: `{ "alarms": Alarm[], "timeZone": "Pacific/Auckland" }` with at most 500 alarms, deleted ones included.
Merges by `updatedAt` (newest wins), remembers `timeZone`, and returns `200`
`{ "alarms": Alarm[] (deleted ones included, no nextRingAt), "serverTime": 1766521800000 }`.
An agent normally doesn't need this endpoint.

### Errors

Every error is JSON: `{ "error": "<human-readable reason>" }`.

| Status | When | What to do |
|---|---|---|
| 400 | Body isn't a JSON object, or a field is invalid (bad time, unknown day, bad date, bad id) | Fix the request using the message. |
| 401 | Missing or wrong token | Check the `Authorization: Bearer …` header. Don't retry with the same token. |
| 404 | No alarm with that id | List alarms again to get current ids. |
| 405 | Method not supported on that path (sent by Vercel) | Use the methods listed above. |
| 409 | `POST` with an `id` that already exists | The alarm was already created; fetch it instead. |
| 500 | Server not configured (no token or no database) or an internal error | Check `/api/health`; retry later. |

### Recipes

```bash
export API=https://<your-project>.vercel.app
export TOKEN=<ALARM_API_TOKEN>
H=(-H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json")

# Wake me at 6:30 tomorrow, once (date in the phone's time zone)
curl -s -X POST "$API/api/alarms" "${H[@]}" -d '{"time":"06:30","date":"2026-12-24","label":"Flight"}'

# Weekdays at 6:45
curl -s -X POST "$API/api/alarms" "${H[@]}" -d '{"time":"06:45","days":"weekdays","label":"Work"}'

# Next time 7:30 comes round (today or tomorrow)
curl -s -X POST "$API/api/alarms" "${H[@]}" -d '{"time":"07:30"}'

# What alarm is set for tomorrow?
curl -s "$API/api/next" "${H[@]}"

# List everything
curl -s "$API/api/alarms" "${H[@]}"

# Switch one off, move one to 08:15 on weekends, delete one
curl -s -X PATCH "$API/api/alarms/<id>" "${H[@]}" -d '{"enabled":false}'
curl -s -X PATCH "$API/api/alarms/<id>" "${H[@]}" -d '{"time":"08:15","days":[6,7]}'
curl -s -X DELETE "$API/api/alarms/<id>" "${H[@]}"
```

Tips for agents:
- To change "tomorrow's alarm", call `GET /api/next`, then `PATCH` the `tomorrow.alarm.id`. If that alarm
  repeats, changing it changes every day it repeats on; to change only tomorrow, switch it off and add a one-off
  alarm instead (and remember to switch the repeating one back on afterwards).
- Work out dates in the `timeZone` the API returns, not in UTC or your own time zone.
- Confirm a change by reading back `nextRingAt` from the response.

## 3. Build and install the Android app

**Easiest: download it from GitHub.** Open the latest release under **Releases** on the repo's front page and
download `remote-alarm-<version>.apk`, then sideload it (allow "install unknown apps" for your browser or file
manager). Every push to `main` runs the **Build** workflow (`.github/workflows/build.yml`), which publishes a
new release numbered `1.0.<build number>`. Pushes to other branches only build the APK, as a workflow artifact.

To build it yourself you need the Android SDK. The easiest way is Android Studio (it includes the SDK and a JDK).

**Android Studio:** File → Open → `android/`, let Gradle sync, then Run, or
Build → Build App Bundle(s) / APK(s) → Build APK(s).

**Command line** (JDK 17+ and the Android SDK with platform 34 and build-tools installed):

```bash
cd android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties   # or set ANDROID_HOME
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

`./gradlew assembleRelease` also works; local builds are signed with your debug key, so they can't be installed
over a GitHub release (or the other way round) without uninstalling first.

### Updating from the app

**Settings → Updates → Check for update** reads the newest release on GitHub (no account or token needed; the
repo is public). If it's newer than the installed version (versions compare as numbers, so 1.0.10 beats 1.0.9),
**Download and install** fetches the APK with a progress bar. Before Android's installer opens, the app checks
that the file is this app, is a newer build, and is signed with the same key as the installed app; anything else
is deleted and not installed. The first time, Android asks you to allow "install unknown apps" for Remote Alarm:
the app opens that setting, and when you come back it carries on. You confirm the install in Android's own
prompt. Alarms are re-armed after the update (the app listens for its own package being replaced).

The button arrived in the release after 1.0.17, so install that release by hand once; from then on the app can update itself.
GitHub allows 60 update checks an hour per network without an account, which is plenty.

### Signing key

GitHub releases are signed with one permanent key, so each new version installs over the last. It is stored in two
repository secrets (Settings → Secrets and variables → Actions): `SIGNING_KEYSTORE_BASE64` (a PKCS12 keystore,
base64-encoded, key alias `remote-alarm`) and `SIGNING_PASSWORD`. Builds on `main` fail without them. Keep a backup of
the keystore and password: if they are lost, everyone has to uninstall the app before installing a new version.

### First run on the phone

1. Open **Remote Alarm** → ⋮ → **Settings**. Enter the server address (`https://<your-project>.vercel.app`)
   and the token, tap **Test connection**, then **Save**.
2. Add alarms with **+**. Tap an alarm to edit it, long-press to delete it, use the switch to turn it on or off.
3. Long-press the home screen → Widgets → **Remote Alarm → Next alarm**.
4. Recommended: Settings → Apps → Remote Alarm → Battery → **Unrestricted / Don't optimise**. Alarms ring
   either way (setAlarmClock is exempt), but some phones delay background sync otherwise, which slows
   remote changes.

## Notes and limits

- **Remote latency:** up to ~15 minutes, because Android limits background jobs. Instant delivery would
  need Firebase Cloud Messaging (a Firebase project and an FCM key on the server); the code is laid out
  so a push could simply call `SyncScheduler.syncNow()`.
- **Target SDK 29** is what you asked for and keeps permissions simple (exact alarms and full-screen
  alarms need no extra prompts). The Play Store would require a newer target; sideloading doesn't.
- **Clocks:** "newest edit wins" uses the phone's clock for phone edits and Vercel's clock for API edits.
  Keep the phone on automatic time.
- **One-off alarms** switch themselves off after ringing, and that change syncs back to the server.
- **Snooze** is phone-only (default 10 minutes, set in Settings).
  A one-off alarm keeps its switch on in the app while it is ringing or snoozed; the API already reports it as off.
- **Dismissing a repeating alarm early** is also phone-only: `GET /api/next` still lists the skipped ring. Editing
  the alarm or switching it off and on cancels the skip.
- **Security:** anyone with the token can change your alarms. Use a long random token and HTTPS only.
