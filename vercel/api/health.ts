import { handle, json } from "../lib/http.js";
import { storageKind } from "../lib/store.js";

/** GET /api/health: no token needed. Shows whether the server is set up. */
export const GET = handle(async () =>
  json({
    ok: true,
    storage: storageKind(),
    tokenConfigured: Boolean(process.env.ALARM_API_TOKEN),
    time: new Date().toISOString(),
  }),
);
