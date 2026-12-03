import { createHash, randomUUID } from "node:crypto";
import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import { createReadStream, existsSync, mkdirSync, readdirSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import { setTimeout as sleep } from "node:timers/promises";
import { ApiError, config, object, type Config } from "./config.js";
import { userFor } from "./auth.js";
import { decodeAudio, inspectWave } from "./audio.js";
import { GeminiProvider, MockProvider, voiceEntry, type Provider, type Speech } from "./provider.js";
import { language, prepare, rule, type Language } from "./text.js";
import { Store, type Job, type Replica } from "./store.js";

function reply(res: ServerResponse, status: number, value?: unknown) {
  if (value !== undefined) res.setHeader("content-type", "application/json; charset=utf-8");
  res.writeHead(status).end(value === undefined ? undefined : JSON.stringify(value));
}

async function body(req: IncomingMessage, limit: number) {
  if (req.headers["content-type"]?.split(";")[0]?.trim().toLowerCase() !== "application/json") throw new ApiError(415, "json_required");
  if (Number(req.headers["content-length"] ?? 0) > limit) throw new ApiError(413, "request_limit");
  const chunks: Buffer[] = [];
  let count = 0;
  for await (const data of req.iterator({destroyOnReturn: false})) {
    const part = Buffer.from(data);
    count += part.length;
    if (count > limit) {
      req.pause();
      throw new ApiError(413, "request_limit");
    }
    chunks.push(part);
  }
  try { return object(JSON.parse(Buffer.concat(chunks).toString("utf8"))); }
  catch { throw new ApiError(400, "invalid_json"); }
}

const safeId = /^[A-Za-z0-9_-]{1,128}$/u;
function replicaData(item: Replica) {
  return {id: item.id, name: item.name, status: item.status, tamilQuality: "pending",
    languages: ["ta-IN", "en-IN"], consentConfirmedAt: new Date(item.consent).toISOString(),
    createdAt: new Date(item.created).toISOString(), updatedAt: new Date(item.updated).toISOString(), errorCode: item.error};
}
const errorCode = (error: unknown) => error instanceof ApiError ? error.code :
  error instanceof Error && ["TimeoutError", "AbortError"].includes(error.name) ? "provider_timeout" : "provider_failed";

export function makeServer(settings: Config, provider: Provider = settings.mock ? new MockProvider() : new GeminiProvider(settings)) {
  mkdirSync(settings.storage, {recursive: true, mode: 0o700});
  const store = new Store(settings);
  const active = new Map<string, AbortController>();
  const replicationTasks = new Set<Promise<void>>();
  const file = (id: string) => join(settings.storage, id + ".wav");
  const staging = (id: string) => join(settings.storage, id + ".part");
  const catalog = provider.listVoices();
  const deletingUsers = new Set<string>();
  const rates = new Map<string, {until: number; calls: number}>();
  let closing = false;
  for (const name of readdirSync(settings.storage)) {
    const item = /^([0-9a-f-]{36})\.(?:wav|part)$/u.exec(name);
    if (item && (name.endsWith(".part") || store.job(item[1]!)?.status !== "ready")) rmSync(join(settings.storage, name), {force: true});
  }
  const clean = () => {
    const now = Date.now();
    for (const item of store.expired(now)) {
      rmSync(file(item.id), {force: true});
      store.removeJob(item.id);
    }
    store.db.prepare("DELETE FROM usage WHERE day<?").run(Math.floor(now / 86400000) - 2);
    for (const [key, value] of rates) if (value.until < now) rates.delete(key);
  };

  async function render(job: Job, controller: AbortController) {
    try {
      const request = JSON.parse(job.request ?? "{}") as Speech;
      if (!catalog.some(item => item.id === request.voiceId)) {
        const replica = store.replica(job.owner, request.voiceId);
        if (!settings.replicate || replica?.status !== "ready" || !replica.provider_id) throw new ApiError(422, "voice_unavailable");
        request.voiceId = replica.provider_id;
      }
      const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(120000)]);
      let bytes: Buffer;
      try { bytes = await provider.synthesize(request, signal); }
      catch (error) {
        if (!(error instanceof ApiError) || error.status !== 429 || request.text.length > 1800) throw error;
        await sleep(750, undefined, {signal});
        bytes = await provider.synthesize(request, signal);
      }
      signal.throwIfAborted();
      if (bytes.length > settings.maxAudio) throw new ApiError(413, "audio_size_limit");
      inspectWave(bytes);
      if (!store.chargeAudio(job.owner, bytes.length, settings.dailyAudio)) throw new ApiError(429, "daily_audio_limit");
      writeFileSync(staging(job.id), bytes, {mode: 0o600, flag: "wx"});
      renameSync(staging(job.id), file(job.id));
      if (!store.finish(job.id, "ready", null, bytes.length)) rmSync(file(job.id), {force: true});
    } catch (error) {
      store.finish(job.id, "failed", errorCode(error));
      rmSync(file(job.id), {force: true});
    } finally {
      rmSync(staging(job.id), {force: true});
      active.delete(job.id);
      pump();
    }
  }
  function pump() {
    while (!closing && active.size < 2) {
      const job = store.claim();
      if (!job) return;
      const controller = new AbortController();
      active.set(job.id, controller);
      void render(job, controller);
    }
  }

  function trackReplication(task: Promise<void>) {
    replicationTasks.add(task);
    void task.finally(() => replicationTasks.delete(task)).catch(() => undefined);
  }

  async function handle(req: IncomingMessage, res: ServerResponse) {
    res.setHeader("cache-control", "no-store");
    res.setHeader("x-content-type-options", "nosniff");
    const user = userFor(settings, req.headers.authorization);
    const pathname = new URL(req.url ?? "/", "http://localhost").pathname;
    const key = user + (pathname.endsWith("/status") ? ":poll" : ":api");
    let rate = rates.get(key);
    if (!rate || rate.until <= Date.now()) {
      if (rates.size >= 10000) throw new ApiError(429, "rate_limit");
      rate = {until: Date.now() + 60000, calls: 0};
      rates.set(key, rate);
    }
    if (++rate.calls > (key.endsWith(":poll") ? 300 : 120)) {
      res.setHeader("retry-after", "60");
      throw new ApiError(429, "rate_limit");
    }
    const route = pathname.replace(/^\/api\/v1(?=\/|$)/u, "");
    if (route === pathname) throw new ApiError(404, "route_not_found");
    const method = req.method;
    const checkUserState = () => {
      if (deletingUsers.has(user)) throw new ApiError(409, "account_deletion_running");
    };
    checkUserState();
    async function deleteVoice(item: Replica) {
      if (["processing", "deleting"].includes(item.status)) throw new ApiError(409, "voice_state_conflict");
      if (item.provider_id) {
        if (!provider.deleteReplicatedVoice) throw new ApiError(503, "replication_unavailable");
        store.updateReplica(item.id, "deleting", null, item.provider_id);
        try { await provider.deleteReplicatedVoice(item.provider_id); }
        catch (error) {
          store.updateReplica(item.id, "disabled", errorCode(error), item.provider_id);
          throw new ApiError(502, "provider_delete_failed");
        }
      }
      store.removeReplica(user, item.id);
    }
    if (method === "DELETE" && route === "/account-data") {
      if (!settings.requireAuth || req.headers["confirm-account-data-deletion"] !== "true") {
        throw new ApiError(400, "explicit_deletion_confirmation_required");
      }
      if (store.replicas(user).some(item => ["processing", "deleting"].includes(item.status))) {
        throw new ApiError(409, "voice_state_conflict");
      }
      deletingUsers.add(user);
      try {
        for (const job of store.userJobs(user)) {
          store.cancel(job.id);
          active.get(job.id)?.abort();
          rmSync(file(job.id), {force: true});
        }
        for (const item of store.replicas(user)) await deleteVoice(item);
        store.clearUserRows(user);
        return reply(res, 204);
      } finally {
        deletingUsers.delete(user);
      }
    }
    if (method === "GET" && route === "/capabilities") {
      const available = settings.maxSamples >= 2 && await provider.supportsVoiceReplication();
      return reply(res, 200, { provider: provider.mock ? "mock" : "google-gemini", sampleRates: [24000],
        voiceReplicationAvailable: available, reason: available ? null : "Voice replication is currently unavailable for this account or configuration." });
    }
    if (method === "GET" && route === "/voices") {
      const replicas = settings.replicate && !provider.mock ? store.replicas(user).filter(item => item.status === "ready")
        .map(item => voiceEntry(item.id, item.name, "Private replicated voice", false, true)) : [];
      return reply(res, 200, { voices: [...catalog, ...replicas] });
    }
    if (route === "/speech/generate" && method === "POST") {
      const input = await body(req, 128000);
      checkUserState();
      const idempotency = req.headers["idempotency-key"];
      if (typeof idempotency !== "string" || !safeId.test(idempotency)) throw new ApiError(400, "idempotency_required");
      if (typeof input.text !== "string" || !input.text.trim()) throw new ApiError(400, "text_required");
      if (input.text.length > settings.maxText) throw new ApiError(413, "text_limit");
      if (typeof input.voiceId !== "string" || !safeId.test(input.voiceId)) throw new ApiError(400, "voice_required");
      if (input.outputFormat !== "wav" || input.sampleRate !== 24000) throw new ApiError(422, "unsupported_output");
      if (input.modelId !== undefined && input.modelId !== settings.model) throw new ApiError(422, "model_unavailable");
      const express = object(input.expression ?? {});
      const selectedLanguage = (["ta", "en", "mixed"].includes(String(input.language)) ? input.language : language(input.text)) as Language;
      const project = typeof input.projectId === "string" && safeId.test(input.projectId) ? input.projectId : "";
      const rules = input.prepared === true ? [] : [
        ...(project ? store.dictionary(user, project).rules : []), ...store.dictionary(user, "").rules,
      ];
      const prepared = input.prepared === true ? input.text.trim() : prepare(input.text, rules, {
        language: selectedLanguage, numbers: input.expandNumbers === true,
        numberLanguage: input.numberLanguage === "ta" || input.numberLanguage === "en" ? input.numberLanguage : undefined,
      }).preparedText;
      if (!prepared || prepared.length > settings.maxText) throw new ApiError(prepared ? 413 : 422, "prepared_text_limit");
      const request: Speech = {text: prepared, voiceId: input.voiceId, model: settings.model, language: selectedLanguage,
        expression: {style: typeof express.style === "string" ? express.style.slice(0, 80) : "Conversational",
          emotion: typeof express.emotion === "string" ? express.emotion.slice(0, 80) : "Neutral"}};
      const hash = createHash("sha256").update(JSON.stringify([request, input.text, input.outputFormat, input.sampleRate])).digest("hex");
      const existing = store.existing(user, idempotency);
      if (existing) {
        if (existing.hash !== hash) throw new ApiError(409, "idempotency_conflict");
        return reply(res, 202, {id: existing.id});
      }
      if (!catalog.some(item => item.id === request.voiceId) &&
          (!settings.replicate || store.replica(user, request.voiceId)?.status !== "ready")) throw new ApiError(404, "voice_not_found");
      const id = randomUUID();
      store.addJob(id, user, idempotency, hash, request, settings);
      reply(res, 202, {id});
      pump();
      return;
    }
    const jobRoute = /^\/speech\/([a-f\d-]{36})(?:\/(status|download))?$/u.exec(route);
    if (jobRoute) {
      const job = store.job(jobRoute[1]!);
      if (!job || job.owner !== user || job.expires <= Date.now()) throw new ApiError(404, "job_not_found");
      if (method === "GET" && jobRoute[2] === "status") return reply(res, 200, {status: job.status, progress: job.progress, errorCode: job.error});
      if (method === "GET" && jobRoute[2] === "download") {
        if (job.status !== "ready" || !existsSync(file(job.id))) throw new ApiError(409, "audio_not_ready");
        res.writeHead(200, {"content-type": "audio/wav", "content-length": job.bytes});
        const stream = createReadStream(file(job.id));
        stream.once("error", () => res.destroy());
        res.once("close", () => stream.destroy());
        stream.pipe(res);
        return;
      }
      if (method === "DELETE" && !jobRoute[2]) {
        store.cancel(job.id);
        active.get(job.id)?.abort();
        rmSync(file(job.id), {force: true});
        return reply(res, 204);
      }
    }
    if (route === "/replicated-voices" && method === "GET") return reply(res, 200, {voices: store.replicas(user).map(replicaData)});
    if (route === "/replicated-voices" && method === "POST") {
      if (!provider.createReplicatedVoice || !await provider.supportsVoiceReplication() || settings.maxSamples < 2) throw new ApiError(403, "replication_unavailable");
      if (replicationTasks.size >= 2) throw new ApiError(429, "replication_capacity");
      const input = await body(req, Math.ceil(settings.maxUpload * 4 / 3) + 4096);
      checkUserState();
      if (input.consentConfirmed !== true) throw new ApiError(422, "consent_required");
      const name = typeof input.name === "string" ? input.name.trim() : "";
      if (!name || name.length > 80) throw new ApiError(400, "invalid_voice_name");
      const reference = decodeAudio(input.referenceWav, settings.maxUpload);
      const consent = decodeAudio(input.consentWav, settings.maxUpload);
      if (reference.length + consent.length > settings.maxUpload) throw new ApiError(413, "upload_size_limit");
      if (reference.equals(consent)) throw new ApiError(422, "separate_consent_recording_required");
      const ref = inspectWave(reference, true), cons = inspectWave(consent, true);
      if (ref.seconds < 10 || ref.seconds > 30 || cons.seconds < 2 || cons.seconds > 60) throw new ApiError(422, "sample_duration");
      if (replicationTasks.size >= 2) throw new ApiError(429, "replication_capacity");
      const id = randomUUID();
      store.startReplica(id, user, name, Date.now());
      const task = (async () => {
        try {
          const providerId = await provider.createReplicatedVoice!(name, reference, consent);
          store.updateReplica(id, "ready", null, providerId);
          store.audit(user, id, "created");
        } catch (error) {
          store.updateReplica(id, "failed", errorCode(error), null);
          store.audit(user, id, "create_failed");
        }
      })();
      trackReplication(task);
      return reply(res, 202, {id, status: "processing"});
    }
    const replicaRoute = /^\/replicated-voices\/([a-f\d-]{36})$/u.exec(route);
    if (replicaRoute) {
      const item = store.replica(user, replicaRoute[1]!);
      if (!item) throw new ApiError(404, "voice_not_found");
      if (method === "GET") return reply(res, 200, replicaData(item));
      if (method === "PATCH") {
        const input = await body(req, 2048);
        checkUserState();
        if (input.enabled !== false || item.status !== "ready") throw new ApiError(409, "voice_state_conflict");
        store.updateReplica(item.id, "disabled", null, item.provider_id);
        return reply(res, 204);
      }
      if (method === "DELETE") {
        await deleteVoice(item);
        return reply(res, 204);
      }
    }
    const dict = /^\/pronunciation-dictionary(?:\/([A-Za-z0-9_-]{1,128}))?$/u.exec(route);
    if (dict) {
      const scope = dict[1] ?? "";
      if (method === "GET") return reply(res, 200, store.dictionary(user, scope));
      if (method === "PUT") {
        const input = await body(req, 160000);
        checkUserState();
        if (!Number.isSafeInteger(input.version) || !Array.isArray(input.rules) || input.rules.length > 256) throw new ApiError(400, "invalid_dictionary");
        return reply(res, 200, store.setDictionary(user, scope, input.version as number, input.rules.map(rule)));
      }
    }
    throw new ApiError(404, "route_not_found");
  }

  const server = createServer({requestTimeout: 60000, headersTimeout: 15000, maxHeaderSize: 8192}, (req, res) => {
    void handle(req, res).catch(error => {
      if (res.headersSent) { res.destroy(); return; }
      if (!req.complete) res.setHeader("connection", "close");
      reply(res, error instanceof ApiError ? error.status : 500, {error: error instanceof ApiError ? error.code : "server_error"});
    });
  });
  const maintenance = setInterval(() => { clean(); pump(); }, 60000).unref();
  server.once("listening", () => { clean(); pump(); });
  server.once("close", () => {
    closing = true;
    clearInterval(maintenance);
    for (const controller of active.values()) controller.abort();
    void (async () => {
      while (active.size) await sleep(20);
      await Promise.allSettled(replicationTasks);
      store.db.close();
    })();
  });
  return server;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    process.umask(0o077);
    const settings = config();
    const server = makeServer(settings);
    server.listen(settings.port, "127.0.0.1", () => console.log(`Tamil Voice Studio ${settings.mock ? "mock" : "Gemini"} backend listening on port ${settings.port}`));
    for (const signal of ["SIGINT", "SIGTERM"] as const) process.once(signal, () => server.close());
  } catch (error) {
    console.error(error instanceof Error ? error.message : "Cannot start speech backend");
    process.exitCode = 1;
  }
}
