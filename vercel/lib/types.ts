/**
 * One alarm. The same shape is used by the Android app, the API and the web remote.
 *
 * - hour/minute are wall-clock time in the phone's time zone.
 * - days uses ISO weekday numbers (1 = Monday ... 7 = Sunday). An empty list means a
 *   one-off alarm, which rings once on `date` (YYYY-MM-DD) and is then switched off.
 * - updatedAt (ms since epoch) decides which copy wins when the phone and the server
 *   both changed the same alarm: the newest edit wins.
 * - deleted is a tombstone, so a delete on one side reaches the other side.
 */
export interface Alarm {
  id: string;
  hour: number;
  minute: number;
  days: number[];
  date: string | null;
  enabled: boolean;
  label: string;
  updatedAt: number;
  deleted: boolean;
}

export class HttpError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}
