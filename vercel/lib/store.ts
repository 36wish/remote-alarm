import { Redis } from "@upstash/redis";
import type { Alarm } from "./types.js";
import { HttpError } from "./types.js";

/** Deleted alarms are remembered this long so a phone that was offline still learns of the delete. */
export const TOMBSTONE_TTL_MS = 30 * 24 * 60 * 60 * 1000;

const ALARMS_KEY = "remote-alarm:alarms";
const TZ_KEY = "remote-alarm:timezone";

export interface Store {
  all(): Promise<Alarm[]>;
  get(id: string): Promise<Alarm | null>;
  putMany(alarms: Alarm[]): Promise<void>;
  removeMany(ids: string[]): Promise<void>;
  getTimeZone(): Promise<string | null>;
  setTimeZone(tz: string): Promise<void>;
}

class RedisStore implements Store {
  constructor(private redis: Redis) {}

  async all(): Promise<Alarm[]> {
    const map = await this.redis.hgetall<Record<string, Alarm | string>>(ALARMS_KEY);
    if (!map) return [];
    return Object.values(map).map((v) => (typeof v === "string" ? (JSON.parse(v) as Alarm) : v));
  }

  async get(id: string): Promise<Alarm | null> {
    const v = await this.redis.hget<Alarm | string>(ALARMS_KEY, id);
    if (v == null) return null;
    return typeof v === "string" ? (JSON.parse(v) as Alarm) : v;
  }

  async putMany(alarms: Alarm[]): Promise<void> {
    if (alarms.length === 0) return;
    const fields: Record<string, string> = {};
    for (const a of alarms) fields[a.id] = JSON.stringify(a);
    await this.redis.hset(ALARMS_KEY, fields);
  }

  async removeMany(ids: string[]): Promise<void> {
    if (ids.length === 0) return;
    await this.redis.hdel(ALARMS_KEY, ...ids);
  }

  async getTimeZone(): Promise<string | null> {
    return (await this.redis.get<string>(TZ_KEY)) ?? null;
  }

  async setTimeZone(tz: string): Promise<void> {
    await this.redis.set(TZ_KEY, tz);
  }
}

/** For local development and tests only. Each serverless instance would have its own copy. */
export class MemoryStore implements Store {
  private alarms = new Map<string, Alarm>();
  private tz: string | null = null;
  async all() {
    return [...this.alarms.values()].map((a) => ({ ...a }));
  }
  async get(id: string) {
    const a = this.alarms.get(id);
    return a ? { ...a } : null;
  }
  async putMany(alarms: Alarm[]) {
    for (const a of alarms) this.alarms.set(a.id, { ...a });
  }
  async removeMany(ids: string[]) {
    for (const id of ids) this.alarms.delete(id);
  }
  async getTimeZone() {
    return this.tz;
  }
  async setTimeZone(tz: string) {
    this.tz = tz;
  }
}

let cached: Store | null = null;

/** Lets tests swap in a store. */
export function setStore(store: Store | null) {
  cached = store;
}

export function storageKind(): "redis" | "memory" | "none" {
  if (redisEnv()) return "redis";
  if (process.env.ALLOW_MEMORY_STORE === "1") return "memory";
  return "none";
}

function redisEnv(): { url: string; token: string } | null {
  const url = process.env.UPSTASH_REDIS_REST_URL || process.env.KV_REST_API_URL;
  const token = process.env.UPSTASH_REDIS_REST_TOKEN || process.env.KV_REST_API_TOKEN;
  return url && token ? { url, token } : null;
}

export function getStore(): Store {
  if (cached) return cached;
  const env = redisEnv();
  if (env) {
    cached = new RedisStore(new Redis({ url: env.url, token: env.token }));
  } else if (process.env.ALLOW_MEMORY_STORE === "1") {
    cached = new MemoryStore();
  } else {
    throw new HttpError(
      500,
      "Storage is not configured. Connect an Upstash Redis store to this Vercel project (see README).",
    );
  }
  return cached;
}
