import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdtemp, rm, readFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { setTimeout as sleep } from "node:timers/promises";
import { config, ApiError } from "../src/config.js";
import { issueToken, userFor } from "../src/auth.js";
import { makeServer } from "../src/server.js";
import { buildRequest, GeminiProvider, MockProvider, readAudio, splitText, type Provider, type Speech } from "../src/provider.js";
import { inspectWave, joinPcm, wave } from "../src/audio.js";
import { prepare, rule } from "../src/text.js";

const TEST_SECRET = "fixture-not-a-real-server-secret-32-bytes";
const sample: Speech = { text: "இந்த relay எப்படி வேலை செய்யுது? It detects light.", language: "mixed",
  voiceId: "Kore", model: "gemini-3.8-flash-tts", expression: {style: "Documentary", emotion: "Curious"} };
const payload = {text: sample.text, voiceId: "mock-tone", language: "mixed", outputFormat: "wav", sampleRate: 24000,
  expression: sample.expression, prepared: true};

test("Tamil, English, mixed preparation and protected terms", () => {
  const s = prepare("[ excited ] இந்த relay, ₹2,499.50 விலை. It detects light. support2@example.com https://example.com/123 [API key] <product-5>",
    [rule({source:"Relay", alias:"ரிலே"})], {numbers:true});
  assert.equal(s.language, "mixed");
  assert.match(s.preparedText, /ரிலே.*ரூபாய்/u);
  assert.match(s.preparedText, /support2@example\.com https:\/\/example\.com\/123 \[API key\] <product-5>/u);
  assert.ok(!s.preparedText.includes("excited") && s.originalText.includes("excited"));
  assert.deepEqual(s.appliedRules, ["Relay"]);
  assert.ok(s.warnings.includes("email_preserved") && s.warnings.includes("url_preserved"));
  assert.equal(prepare("சென்னை").language, "ta");
  assert.equal(prepare("   Cafe\u0301   in  Chennai!  ").preparedText, "Café in Chennai!");
  assert.equal(prepare(" 25%  8.5  001  2026-11-30", [], {numbers:true}).preparedText,
    "twenty five percent eight point five zero zero one thirty November two thousand twenty six");
  assert.equal(prepare("red coil, Relay, rerelay, LED", [
    rule({source:"red coil",alias:"சிவப்பு காயில்"}), rule({source:"relay",alias:"ரிலே",caseSensitive:true}),
    rule({source:"LED",alias:"எல் ஈ டி"}),
  ]).preparedText, "சிவப்பு காயில், Relay, rerelay, எல் ஈ டி");
});

test("Gemini maps the model and creates a single structured mixed transcript", () => {
  const out = buildRequest(sample);
  assert.equal(out.model, sample.model);
  assert.equal(out.generation_config.speech_config[0]?.voice, "Kore");
  const part = out.input[0]?.content[0];
  assert.equal(part?.text, sample.text);
  assert.match(part?.annotations[0]?.style ?? "", /Documentary, Curious/u);
  assert.equal(out.store, false);
  assert.deepEqual(splitText(sample.text), [sample.text]);
  assert.ok(splitText("தமிழ் ".repeat(1500)).every(part => part.length <= 1800));
});

test("Gemini preserves existing WAV and wraps explicitly tagged raw PCM", async () => {
  const raw = Buffer.alloc(4800), expected = wave(raw);
  const response = (data: Buffer, mime_type: string) => ({steps: [{type:"model_output",content:[
    {type:"audio", data:data.toString("base64"), mime_type},
  ]}]});
  assert.deepEqual(readAudio(response(expected,"audio/wav"), 10000), expected);
  assert.deepEqual(readAudio(response(raw,"audio/l16"), 10000), expected);
  assert.throws(() => readAudio(response(raw,"audio/mpeg"), 10000), ApiError);
  const client = new GeminiProvider(config({GEMINI_API_KEY:"fixture-only"}), async (url, options) => {
    assert.equal(String(url), "https://generativelanguage.googleapis.com/v1beta/interactions");
    assert.equal((options?.headers as Record<string,string>)["x-goog-api-key"], "fixture-only");
    assert.equal(options?.redirect, "error");
    return new Response(JSON.stringify(response(expected,"audio/wav")));
  });
  assert.deepEqual(await client.synthesize(sample, new AbortController().signal), expected);
});

test("multi-part PCM joins with bounded crossfades", () => {
  const first = Buffer.alloc(1000), second = Buffer.alloc(1000);
  for (let i = 0; i < 1000; i += 2) { first.writeInt16LE(1000,i); second.writeInt16LE(2500,i); }
  const output = joinPcm([first, second], false);
  assert.equal(output.length, 1712);
  assert.ok(output.readInt16LE(712) >= 1000 && output.readInt16LE(712) < 2000);
  assert.equal(inspectWave(wave(output)).rate, 24000);
});

test("production authentication is required and tokens expire", () => {
  assert.throws(() => config({NODE_ENV:"production", REQUIRE_AUTH:"false"}));
  const settings = config({REQUIRE_AUTH:"true", AUTH_SECRET:TEST_SECRET});
  assert.equal(userFor(settings, "Bearer " + issueToken(TEST_SECRET, "alice", 10, 100), 105), "alice");
  assert.throws(() => userFor(settings, "Bearer " + issueToken(TEST_SECRET, "alice", 10, 100), 110), ApiError);
  assert.throws(() => userFor(settings, "Bearer " + issueToken("different-fixture-secret-that-is-long", "alice"), 100), ApiError);
});

async function withServer(provider: Provider, callback: (call: (path: string, method?: string, data?: unknown,
  user?: string, key?: string, confirmDeletion?: boolean) => Promise<Response>, dir: string) => Promise<void>, extra: NodeJS.ProcessEnv = {}) {
  const dir = await mkdtemp(join(tmpdir(), "tvs-mock-"));
  const settings = config({ DATABASE_URL:join(dir,"jobs.sqlite"), AUDIO_STORAGE_PATH:join(dir,"audio"),
    REQUIRE_AUTH:"true", AUTH_SECRET:TEST_SECRET, ...extra });
  const server = makeServer(settings, provider);
  server.listen(0, "127.0.0.1");
  await once(server,"listening");
  try {
    const address = server.address();
    if (!address || typeof address === "string") throw Error();
    await callback((path, method = "GET", data, user = "alice", key = "test-1", confirmDeletion = false) =>
      fetch(`http://127.0.0.1:${address.port}/api/v1${path}`, {method, headers: {
        "Content-Type":"application/json", "Idempotency-Key":key,
        ...(user ? {Authorization:"Bearer " + issueToken(TEST_SECRET, user)} : {}),
        ...(confirmDeletion ? {"Confirm-Account-Data-Deletion":"true"} : {}),
      }, body:data === undefined ? undefined : JSON.stringify(data)}), dir);
  } finally {
    server.close();
    await once(server, "close");
    await sleep(50);
    await rm(dir,{ recursive:true,force:true });
  }
}

test("mock HTTP flow verifies access, quotas, idempotency, WAV download and cancellation", async () => {
  await withServer(new MockProvider(), async (call, dir) => {
    assert.equal((await call("/voices","GET",undefined,"")).status, 401);
    const capability = await (await call("/capabilities")).json();
    assert.equal(capability.voiceReplicationAvailable,false);
    assert.equal((await call("/replicated-voices","POST",{})).status,403);
    assert.equal((await call("/voices")).status,200);
    const create = await call("/speech/generate","POST",payload);
    assert.equal(create.status,202);
    const { id } = await create.json();
    assert.equal((await (await call("/speech/generate","POST",payload)).json()).id,id);
    assert.equal((await call("/speech/generate","POST",{...payload,text:"Different"})).status,409);
    assert.equal((await call("/speech/generate","POST",{...payload,text:"x".repeat(12001)})).status,413);
    for (const path of ["status","download"]) assert.equal((await call(`/speech/${id}/${path}`,"GET",undefined,"bob")).status,404);
    let status = "";
    for (let i=0;i<20 && status!=="ready";i++) {
      status = (await (await call(`/speech/${id}/status`)).json()).status;
      await sleep(10);
    }
    assert.equal(status,"ready");
    const result = await call(`/speech/${id}/download`);
    assert.equal(result.headers.get("content-type"),"audio/wav");
    assert.equal(inspectWave(Buffer.from(await result.arrayBuffer())).rate,24000);
    assert.equal((await call(`/speech/${id}`,"DELETE")).status,204);
    assert.equal((await (await call(`/speech/${id}/status`)).json()).status,"cancelled");
    await assert.rejects(readFile(join(dir,"audio",id + ".wav")), {code:"ENOENT"});
    await assert.rejects(readFile(join(dir,"audio",id + ".part")), {code:"ENOENT"});
    assert.equal((await call("/pronunciation-dictionary","PUT",{version:0,rules:[{source:"relay",alias:"ரிலே"}]})).status,200);
    assert.equal((await (await call("/pronunciation-dictionary","GET",undefined,"bob")).json()).version,0);
    assert.equal((await call("/pronunciation-dictionary","PUT",{version:0,rules:[]})).status,409);
    assert.equal((await call("/account-data","DELETE")).status,400);
    assert.equal((await call("/account-data","DELETE",undefined,"alice","test-1",true)).status,204);
    assert.equal((await call(`/speech/${id}/status`)).status,404);
    assert.equal((await (await call("/pronunciation-dictionary")).json()).version,0);
    for (let i=0;i<125;i++) await (await call("/voices")).text();
    assert.equal((await call("/voices")).status,429);
  });
});

test("replica consent, provider IDs, per-user catalog and deletion through the provider", async () => {
  const mock = new MockProvider();
  let deleted = "";
  const fixture: Provider = {
    mock:false, listVoices:() => mock.listVoices(), synthesize:(s,signal) => mock.synthesize(s,signal),
    supportsVoiceReplication:async () => true, createReplicatedVoice:async () => "voice_private_fixture",
    deleteReplicatedVoice:async id => {deleted = id;},
  };
  await withServer(fixture, async call => {
    assert.equal((await call("/replicated-voices","POST",{name:"Fixture"})).status,422);
    const original = Buffer.alloc(480000), approval = Buffer.alloc(96000);
    for (let i=0;i<original.length;i+=2) original.writeInt16LE(i % 1300,i);
    for (let i=0;i<approval.length;i+=2) approval.writeInt16LE(i % 1700,i);
    const body = {name:"Verified fixture",consentConfirmed:true,referenceWav:wave(original).toString("base64"),consentWav:wave(approval).toString("base64")};
    const created = await call("/replicated-voices","POST",body);
    assert.equal(created.status,202);
    const {id} = await created.json();
    const listing = await (await call("/replicated-voices")).text();
    assert.match(listing,/Verified fixture/u);
    assert.ok(!listing.includes("voice_private_fixture"));
    assert.equal((await (await call("/replicated-voices","GET",undefined,"bob")).json()).voices.length,0);
    assert.equal((await call("/replicated-voices/" + id,"DELETE",undefined,"bob")).status,404);
    assert.equal((await call("/replicated-voices/" + id,"DELETE")).status,204);
    assert.equal(deleted,"voice_private_fixture");
  }, {ENABLE_VOICE_REPLICATION:"true"});
});
