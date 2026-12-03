import { ApiError, object, type Config } from "./config.js";
import { decodeAudio, inspectWave, joinPcm, wave } from "./audio.js";
import type { Language } from "./text.js";

export const styles = ["Conversational", "Documentary", "Narration", "Storytelling", "Newsreader",
  "Educational", "Advertisement", "Devotional", "Customer support"];
const emotions = ["Neutral", "Curious", "Excited", "Calm", "Serious", "Warm"];
const catalog = new Map(Object.entries({ Kore: "Firm", Charon: "Informative", Puck: "Upbeat", Aoede: "Breezy",
  Sulafat: "Warm", Algenib: "Gravelly", Vindemiatrix: "Gentle", Achernar: "Soft" }));
export const chunkLimit = 1800;
const format = {type: "audio", mime_type: "audio/wav", sample_rate: 24000};
const api = "https://generativelanguage.googleapis.com/v1beta/";

export type Speech = {
  text: string; voiceId: string; model: string; language: Language;
  expression: { style: string; emotion: string };
};

export interface Provider {
  readonly mock: boolean;
  listVoices(): { id: string; name: string; provider: string; languages: string[]; description: string;
    tamilQuality: string; mixedLanguageVerified: boolean; recommendedUse: string; replicated: boolean;
    capabilities: {formats: string[]; maxChars: number; controls: string[]; styles: string[]; emotions: string[]} }[];
  synthesize(speech: Speech, signal: AbortSignal): Promise<Buffer>;
  supportsVoiceReplication(): Promise<boolean>;
  createReplicatedVoice?(name: string, reference: Buffer, consent: Buffer): Promise<string>;
  deleteReplicatedVoice?(providerId: string): Promise<void>;
}

export function voiceEntry(id: string, name: string, description: string, mock = false, replicated = false) {
  return {
    id, name, provider: mock ? "Mock · test tone" : "Google Gemini", languages: ["ta-IN", "en-IN"],
    description, tamilQuality: "pending", mixedLanguageVerified: false, recommendedUse: description, replicated,
    capabilities: { formats: ["wav"], maxChars: chunkLimit, controls: [], styles, emotions },
  };
}

export function buildRequest(request: Speech) {
  const speechStyle = styles.includes(request.expression.style) ? request.expression.style : "Conversational";
  const emotion = emotions.includes(request.expression.emotion) ? request.expression.emotion : "Neutral";
  const pronunciation = request.language === "en" ? "Use clear Indian English."
    : "Use natural Tamil Nadu pronunciation and pronounce English technical terms naturally.";
  const style = `${pronunciation} Use clear articulation and natural pacing. Speak only the transcript. No music or extra words. Delivery: ${speechStyle}, ${emotion}.`;
  return { model: request.model, store: false, input: [{type: "user_input", content: [{
    type: "text", text: request.text, annotations: [{type: "speech_metadata", style}],
  }]}], response_format: format, generation_config: { speech_config: [{voice: request.voiceId}] } };
}

export function readAudio(response: unknown, limit: number) {
  const raw = object(response);
  const parts = (Array.isArray(raw.steps) ? raw.steps : []).flatMap(step =>
    step?.type === "model_output" && Array.isArray(step.content) ? step.content : []);
  const candidates = parts.filter(part => part?.type === "audio");
  if (candidates.length !== 1) throw new ApiError(502, "provider_audio_missing");
  const audio = candidates[0];
  const bytes = decodeAudio(audio.data, limit);
  const output = bytes.toString("ascii", 0, 4) === "RIFF" ? bytes
    : /^audio\/(?:l16|pcm)(?:;|$)/iu.test(audio.mime_type ?? "") ? wave(bytes, audio.sample_rate ?? 24000)
      : (() => { throw new ApiError(502, "provider_audio_format"); })();
  inspectWave(output);
  return output;
}

async function responseJson(response: Response, maxBytes: number) {
  if (!response.ok) {
    await response.body?.cancel();
    throw new ApiError(response.status === 429 ? 429 : response.status === 403 ? 403 : response.status >= 500 ? 502 : 422, "provider_request_failed");
  }
  const reader = response.body?.getReader();
  if (!reader) throw new ApiError(502, "provider_response_empty");
  const chunks: Uint8Array[] = [];
  let length = 0;
  try {
    while (true) {
      const read = await reader.read();
      if (read.done) break;
      length += read.value.length;
      if (length > maxBytes) throw new ApiError(502, "provider_response_too_large");
      chunks.push(read.value);
    }
    return object(JSON.parse(Buffer.concat(chunks).toString("utf8")));
  } finally {
    await reader.cancel().catch(() => undefined);
  }
}

export class GeminiProvider implements Provider {
  readonly mock = false;
  constructor(private readonly settings: Config, private readonly fetcher: typeof fetch = fetch) {}
  listVoices() {
    return [...catalog.entries()].sort(([a], [b]) => Number(b === this.settings.voice) - Number(a === this.settings.voice))
      .map(([name, description]) => voiceEntry(name, name, description));
  }

  private async request(path: string, method: string, payload: unknown, signal: AbortSignal, maxBytes = 1024 * 1024) {
    const response = await this.fetcher(new URL(path, api), {
      method, headers: { "x-goog-api-key": this.settings.key, "content-type": "application/json" },
      body: payload === undefined ? undefined : JSON.stringify(payload), redirect: "error", signal,
    });
    if (method === "DELETE" && (response.ok || response.status === 404)) {
      await response.body?.cancel();
      return {};
    }
    return responseJson(response, maxBytes);
  }

  async synthesize(speech: Speech, signal: AbortSignal) {
    const output: Buffer[] = [];
    let size = 0;
    const chunks = splitText(speech.text);
    for (const text of chunks) {
      const json = await this.request("interactions", "POST", buildRequest({...speech, text}), signal,
        Math.ceil(this.settings.maxAudio * 4 / 3) + 65536);
      const audio = readAudio(json, this.settings.maxAudio);
      if (chunks.length === 1) return audio;
      const { pcm, rate, channels, bits } = inspectWave(audio);
      if (rate !== 24000 || channels !== 1 || bits !== 16) throw new ApiError(502, "provider_chunk_format");
      size += pcm.length;
      if (size + 44 > this.settings.maxAudio) throw new ApiError(413, "audio_size_limit");
      output.push(pcm);
    }
    return wave(joinPcm(output, this.settings.trimSilence));
  }

  private capability?: { expires: number; available: boolean };
  async supportsVoiceReplication() {
    if (!this.settings.replicate || !this.settings.paidReplicationConfirmed || !this.settings.storeVoice || !/^gemini-3\.8-flash(?:-lite)?-tts$/u.test(this.settings.model)) return false;
    if (this.capability && this.capability.expires > Date.now()) return this.capability.available;
    try {
      await this.request("voices?type=replicated", "GET", undefined, AbortSignal.timeout(8000));
      this.capability = { expires: Date.now() + 60000, available: true };
      return true;
    } catch {
      this.capability = { expires: Date.now() + 15000, available: false };
      return false;
    }
  }
  async createReplicatedVoice(name: string, reference: Buffer, consent: Buffer) {
    const audio = (data: Buffer) => ({mime_type: "audio/wav", data: data.toString("base64")});
    const response = await this.request("voices", "POST", { store: true, voice: {
      model: this.settings.model, type: "replicated", display_name: name,
      replicated: { source_audio: audio(reference), consent_audio: audio(consent) },
    }}, AbortSignal.timeout(55000)).catch(error => {
      if (error instanceof ApiError && error.status === 403) this.capability = { expires: Date.now() + 60000, available: false };
      throw error;
    });
    const id = response.id;
    if (typeof id !== "string" || !/^voice_[A-Za-z0-9_-]+$/u.test(id) ||
        (typeof response.state === "string" && !["READY", "ACTIVE", "ready", "active"].includes(response.state))) {
      throw new ApiError(502, "provider_voice_not_ready");
    }
    return id;
  }
  async deleteReplicatedVoice(id: string) {
    await this.request("voices/" + encodeURIComponent(id), "DELETE", undefined, AbortSignal.timeout(15000));
  }
}

export function splitText(text: string) {
  const segments = new Intl.Segmenter("ta-IN", {granularity: "sentence"});
  const chunks: string[] = [];
  for (let todo of text.split(/\n+/u).map(part => part.trim()).filter(Boolean)) {
    while (todo.length > chunkLimit) {
      const boundaries = [...segments.segment(todo)].map(s => s.index).filter(i => i > 0 && i <= chunkLimit);
      const gap = todo.lastIndexOf(" ", chunkLimit);
      const cut = boundaries.at(-1) ?? (gap > 0 ? gap : chunkLimit);
      const graphemes = new Intl.Segmenter("ta-IN", {granularity: "grapheme"});
      const stop = [...graphemes.segment(todo.slice(0, cut + 16))].map(s => s.index).filter(i => i > 0 && i <= cut).at(-1) ?? cut;
      chunks.push(todo.slice(0, stop).trim());
      todo = todo.slice(stop).trim();
    }
    if (todo) chunks.push(todo);
  }
  return chunks;
}

export class MockProvider implements Provider {
  readonly mock = true;
  listVoices() { return [voiceEntry("mock-tone", "Mock test tone", "Development audio fixture", true)]; }
  async supportsVoiceReplication() { return false; }
  async synthesize(speech: Speech, signal: AbortSignal) {
    signal.throwIfAborted();
    const count = Math.min(48000, 6000 + speech.text.length * 50);
    const pcm = Buffer.alloc(count * 2);
    for (let i = 0; i < count; ++i) {
      const fade = Math.min(1, i / 150, (count - 1 - i) / 150);
      pcm.writeInt16LE(Math.round(Math.sin(i * Math.PI * 2 * 350 / 24000) * 2600 * fade), i * 2);
    }
    return wave(pcm);
  }
}
