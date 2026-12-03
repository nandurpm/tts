import { mkdirSync } from "node:fs";
import { dirname } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { fileURLToPath } from "node:url";
import { ApiError, type Config } from "./config.js";
import type { Speech } from "./provider.js";
import type { Rule } from "./text.js";

export type Job = { id: string; owner: string; key: string; hash: string; status: string;
  created: number; expires: number; progress: number; updated: number; request: string | null;
  voice: string; model: string; language: string; bytes: number; error: string | null };
export type Replica = {id: string; owner: string; name: string; provider_id: string | null;
  status: string; consent: number; created: number; updated: number; error: string | null};

export class Store {
  readonly db: DatabaseSync;
  private dictionaryCache = new Map<string, { version: number; rules: Rule[] }>();
  constructor(settings: Config) {
    const path = typeof settings.databasePath === "string" ? settings.databasePath : fileURLToPath(settings.databasePath);
    mkdirSync(dirname(path), {recursive: true, mode: 0o700});
    this.db = new DatabaseSync(path);
    this.db.exec(`
      PRAGMA journal_mode = WAL;
      PRAGMA busy_timeout = 5000;
      CREATE TABLE IF NOT EXISTS jobs (
        id TEXT PRIMARY KEY, owner TEXT NOT NULL, key TEXT NOT NULL, hash TEXT NOT NULL,
        status TEXT NOT NULL, created INTEGER NOT NULL, expires INTEGER NOT NULL,
        progress INTEGER NOT NULL, updated INTEGER NOT NULL, request TEXT,
        voice TEXT NOT NULL, model TEXT NOT NULL, language TEXT NOT NULL,
        bytes INTEGER NOT NULL DEFAULT 0, error TEXT, UNIQUE(owner, key));
      CREATE INDEX IF NOT EXISTS jobs_status ON jobs(status, created);
      CREATE TABLE IF NOT EXISTS usage (owner TEXT NOT NULL, day INTEGER NOT NULL, chars INTEGER NOT NULL,
        bytes INTEGER NOT NULL, PRIMARY KEY(owner, day));
      CREATE TABLE IF NOT EXISTS replicas (
        id TEXT PRIMARY KEY, owner TEXT NOT NULL, name TEXT NOT NULL, provider_id TEXT,
        status TEXT NOT NULL, consent INTEGER NOT NULL, created INTEGER NOT NULL, updated INTEGER NOT NULL, error TEXT);
      CREATE TABLE IF NOT EXISTS audit (owner TEXT NOT NULL, voice TEXT NOT NULL, event TEXT NOT NULL, occurred INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS dictionaries (owner TEXT NOT NULL, scope TEXT NOT NULL,
        version INTEGER NOT NULL, rules TEXT NOT NULL, PRIMARY KEY(owner, scope));
    `);
    this.db.prepare("UPDATE jobs SET status='failed', error='interrupted', request=NULL, updated=? WHERE status='running'").run(Date.now());
    this.db.prepare("UPDATE replicas SET status='failed', error='interrupted', updated=? WHERE status='processing'").run(Date.now());
    this.db.prepare("UPDATE replicas SET status='disabled', updated=? WHERE status='deleting'").run(Date.now());
  }

  job(id: string) { return this.db.prepare("SELECT * FROM jobs WHERE id=?").get(id) as Job | undefined; }
  existing(owner: string, key: string) {
    return this.db.prepare("SELECT * FROM jobs WHERE owner=? AND key=?").get(owner, key) as Job | undefined;
  }
  addJob(id: string, owner: string, key: string, hash: string, speech: Speech, settings: Config) {
    const now = Date.now(), day = Math.floor(now / 86400000);
    this.db.exec("BEGIN IMMEDIATE");
    try {
      const active = this.db.prepare("SELECT count(*) AS total FROM jobs WHERE owner=? AND status IN ('queued','running')").get(owner);
      if (Number(active?.total) >= 12) throw new ApiError(429, "queued_job_limit");
      const usage = this.db.prepare("SELECT chars FROM usage WHERE owner=? AND day=?").get(owner, day);
      if (Number(usage?.chars ?? 0) + speech.text.length > settings.dailyChars) throw new ApiError(429, "daily_text_limit");
      this.db.prepare(`INSERT INTO jobs (id,owner,key,hash,status,created,expires,progress,updated,request,voice,model,language)
        VALUES (?,?,?,?,'queued',?,?,0,?,?,?,?,?)`).run(id, owner, key, hash, now, now + settings.retention, now,
          JSON.stringify(speech), speech.voiceId, speech.model, speech.language);
      this.db.prepare(`INSERT INTO usage VALUES (?,?,?,0) ON CONFLICT(owner,day) DO UPDATE SET chars=chars+excluded.chars`)
        .run(owner, day, speech.text.length);
      this.db.exec("COMMIT");
    } catch (error) {
      this.db.exec("ROLLBACK");
      throw error;
    }
  }

  claim(): Job | undefined {
    return this.db.prepare(`UPDATE jobs SET status='running',progress=5,updated=? WHERE id=
      (SELECT id FROM jobs WHERE status='queued' AND expires>? ORDER BY created LIMIT 1) RETURNING *`)
      .get(Date.now(), Date.now()) as Job | undefined;
  }
  finish(id: string, status: "ready" | "failed", error: string | null, bytes = 0) {
    return this.db.prepare("UPDATE jobs SET status=?, error=?, bytes=?, progress=?, request=NULL, updated=? WHERE id=? AND status='running'")
      .run(status, error, bytes, status === "ready" ? 100 : 0, Date.now(), id).changes;
  }
  chargeAudio(owner: string, bytes: number, limit: number) {
    const day = Math.floor(Date.now() / 86400000);
    if (bytes > limit) return false;
    return this.db.prepare(`INSERT INTO usage VALUES (?,?,0,?) ON CONFLICT(owner,day) DO UPDATE SET bytes=bytes+excluded.bytes
      WHERE usage.bytes+excluded.bytes<=?`).run(owner, day, bytes, limit).changes === 1;
  }
  cancel(id: string) {
    this.db.prepare("UPDATE jobs SET status='cancelled',request=NULL,bytes=0,updated=? WHERE id=?").run(Date.now(), id);
  }
  expired(now: number) {
    return this.db.prepare("SELECT id FROM jobs WHERE expires<=? AND status!='running'").all(now) as {id: string}[];
  }
  removeJob(id: string) { this.db.prepare("DELETE FROM jobs WHERE id=?").run(id); }

  userJobs(owner: string) {
    return this.db.prepare("SELECT id FROM jobs WHERE owner=?").all(owner) as {id: string}[];
  }
  clearUserRows(owner: string) {
    this.db.exec("BEGIN IMMEDIATE");
    try {
      this.db.prepare("DELETE FROM jobs WHERE owner=?").run(owner);
      this.db.prepare("DELETE FROM dictionaries WHERE owner=?").run(owner);
      this.db.prepare("DELETE FROM audit WHERE owner=?").run(owner);
      this.db.exec("COMMIT");
      for (const key of this.dictionaryCache.keys()) if (key.startsWith(owner + "/")) this.dictionaryCache.delete(key);
    } catch (error) {
      this.db.exec("ROLLBACK");
      throw error;
    }
  }

  replicas(owner: string) {
    return this.db.prepare("SELECT * FROM replicas WHERE owner=? ORDER BY created DESC").all(owner) as unknown as Replica[];
  }
  replica(owner: string, id: string) {
    return this.db.prepare("SELECT * FROM replicas WHERE owner=? AND id=?").get(owner, id) as Replica | undefined;
  }
  startReplica(id: string, owner: string, name: string, now: number) {
    const items = this.replicas(owner);
    if (items.filter(item => item.status === "processing").length || items.length >= 20) throw new ApiError(429, "voice_limit");
    this.db.prepare("INSERT INTO replicas VALUES (?,?,?,NULL,'processing',?,?,?,NULL)").run(id, owner, name, now, now, now);
    this.audit(owner, id, "create_requested");
  }
  updateReplica(id: string, status: string, error: string | null, providerId: string | null) {
    this.db.prepare("UPDATE replicas SET status=?, error=?, provider_id=?, updated=? WHERE id=?")
      .run(status, error, providerId, Date.now(), id);
  }
  removeReplica(owner: string, id: string) {
    this.db.prepare("DELETE FROM replicas WHERE owner=? AND id=?").run(owner, id);
    this.audit(owner, id, "deleted");
  }
  audit(owner: string, id: string, event: string) {
    this.db.prepare("INSERT INTO audit VALUES (?,?,?,?)").run(owner, id, event, Date.now());
  }
  dictionary(owner: string, scope: string) {
    const key = owner + "/" + scope;
    const cached = this.dictionaryCache.get(key);
    if (cached) return cached;
    const row = this.db.prepare("SELECT version,rules FROM dictionaries WHERE owner=? AND scope=?").get(owner, scope) as {version: number; rules: string} | undefined;
    const value = row ? {version: row.version, rules: JSON.parse(row.rules) as Rule[]} : {version: 0, rules: [] as Rule[]};
    if (this.dictionaryCache.size >= 256) this.dictionaryCache.clear();
    this.dictionaryCache.set(key, value);
    return value;
  }
  setDictionary(owner: string, scope: string, version: number, rules: Rule[]) {
    if (this.dictionary(owner, scope).version !== version) throw new ApiError(409, "dictionary_version_conflict");
    const next = version + 1;
    this.db.prepare("INSERT INTO dictionaries VALUES (?,?,?,?) ON CONFLICT(owner,scope) DO UPDATE SET version=excluded.version,rules=excluded.rules")
      .run(owner, scope, next, JSON.stringify(rules));
    this.dictionaryCache.delete(owner + "/" + scope);
    return {version: next, rules};
  }
}
