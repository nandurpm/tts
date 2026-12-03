import { resolve } from "node:path";

export function config(env: NodeJS.ProcessEnv = process.env) {
  const flag = (key: string, fallback: boolean) => {
    if (env[key] === undefined) return fallback;
    if (env[key] === "true") return true;
    if (env[key] === "false") return false;
    throw new Error(`Invalid boolean for ${key}`);
  };
  const limit = (key: string, fallback: number, min: number, max: number) => {
    const value = Number(env[key] ?? fallback);
    if (!Number.isSafeInteger(value) || value < min || value > max) throw new Error(`Invalid ${key}`);
    return value;
  };
  const production = env.NODE_ENV === "production";
  const requireAuth = flag("REQUIRE_AUTH", production);
  const authSecret = env.AUTH_SECRET ?? "";
  if (production && !requireAuth) throw new Error("Production requires authentication");
  if (requireAuth && Buffer.byteLength(authSecret) < 32) throw new Error("AUTH_SECRET requires at least 32 bytes");
  const key = env.GEMINI_API_KEY?.trim() ?? "";
  const requested = env.TTS_PROVIDER ?? "gemini";
  const allowMock = flag("ENABLE_MOCK_PROVIDER", !production);
  if (requested !== "gemini" && requested !== "mock") throw new Error("Invalid TTS_PROVIDER");
  if (!allowMock && (requested === "mock" || !key)) throw new Error("Configure a Gemini key or enable the mock provider");
  const mock = requested === "mock" || !key;
  const storage = resolve(env.AUDIO_STORAGE_PATH || "./runtime/audio");
  const database = env.DATABASE_URL || resolve(storage, "../studio.sqlite");
  const databasePath = database.startsWith("file:") ? new URL(database) : resolve(database);
  if (database.includes("://") && !database.startsWith("file:")) throw new Error("DATABASE_URL must be a SQLite file");
  return {
    production, requireAuth, authSecret, mock, key, storage, databasePath,
    model: env.GEMINI_TTS_MODEL || "gemini-3.8-flash-tts",
    voice: env.GEMINI_VOICE || "Kore",
    port: limit("PORT", 8080, 1, 65535),
    maxText: limit("MAX_TEXT_CHARS", 12000, 32, 12000),
    maxUpload: limit("MAX_UPLOAD_BYTES", 25000000, 48000, 25000000),
    maxSamples: limit("MAX_VOICE_SAMPLES", 2, 1, 10),
    maxAudio: limit("MAX_AUDIO_BYTES", 24 * 1024 * 1024, 48000, 24 * 1024 * 1024),
    dailyAudio: limit("MAX_DAILY_AUDIO_BYTES", 96 * 1024 * 1024, 48000, 256 * 1024 * 1024),
    dailyChars: limit("MAX_DAILY_TEXT_CHARS", 60000, 32, 1000000),
    retention: limit("AUDIO_RETENTION_DAYS", 7, 1, 90) * 86400000,
    replicate: flag("ENABLE_VOICE_REPLICATION", false),
    paidReplicationConfirmed: flag("GEMINI_REPLICATION_PAID_PROJECT_CONFIRMED", false),
    trimSilence: flag("TRIM_STITCHED_SILENCE", false),
    storeVoice: flag("VOICE_REPLICATION_STORE", true),
  };
}
export type Config = ReturnType<typeof config>;

export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string) { super(code); }
}

export function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw new ApiError(400, "invalid_input");
  return value as Record<string, unknown>;
}
