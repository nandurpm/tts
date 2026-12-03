import { ApiError } from "./config.js";

export function wave(pcm: Buffer, rate = 24000) {
  if (pcm.length === 0 || pcm.length % 2) throw new ApiError(422, "invalid_pcm");
  const header = Buffer.alloc(44);
  header.write("RIFF"); header.writeUInt32LE(36 + pcm.length, 4);
  header.write("WAVEfmt ", 8); header.writeUInt32LE(16, 16);
  header.writeUInt16LE(1, 20); header.writeUInt16LE(1, 22);
  header.writeUInt32LE(rate, 24); header.writeUInt32LE(rate * 2, 28);
  header.writeUInt16LE(2, 32); header.writeUInt16LE(16, 34);
  header.write("data", 36); header.writeUInt32LE(pcm.length, 40);
  return Buffer.concat([header, pcm]);
}

export function inspectWave(bytes: Buffer, recording = false) {
  const invalid = () => new ApiError(422, "invalid_wav");
  if (bytes.length < 44 || bytes.toString("ascii", 0, 4) !== "RIFF" ||
      bytes.toString("ascii", 8, 12) !== "WAVE" || bytes.readUInt32LE(4) + 8 !== bytes.length) throw invalid();
  let format: {rate: number; channels: number; bits: number; stride: number} | undefined;
  let data: Buffer | undefined;
  for (let offset = 12; offset + 8 <= bytes.length;) {
    const length = bytes.readUInt32LE(offset + 4);
    const start = offset + 8;
    if (start + length > bytes.length) throw invalid();
    const tag = bytes.toString("ascii", offset, offset + 4);
    if (tag === "fmt " && length >= 16) {
      const channels = bytes.readUInt16LE(start + 2);
      const rate = bytes.readUInt32LE(start + 4);
      const stride = bytes.readUInt16LE(start + 12);
      const bits = bytes.readUInt16LE(start + 14);
      if (bytes.readUInt16LE(start) !== 1 || ![1, 2].includes(channels) || ![8, 16].includes(bits) ||
          rate < 8000 || rate > 96000 || stride !== channels * bits / 8 ||
          bytes.readUInt32LE(start + 8) !== rate * stride) throw invalid();
      format = {rate, channels, bits, stride};
    } else if (tag === "data") {
      if (data) throw invalid();
      data = bytes.subarray(start, start + length);
    }
    offset = start + length + (length % 2);
  }
  if (!format || !data?.length || data.length % format.stride) throw invalid();
  const seconds = data.length / (format.stride * format.rate);
  if (recording) {
    if (format.bits !== 16) throw invalid();
    let audible = 0, clipped = 0;
    for (let i = 0; i < data.length; i += 2) {
      const level = Math.abs(data.readInt16LE(i));
      if (level > 300) audible++;
      if (level >= 32750) clipped++;
    }
    if (audible < data.length * 0.015 || clipped > data.length * 0.025) {
      throw new ApiError(422, "sample_volume_or_clipping");
    }
  }
  return { ...format, seconds, pcm: data };
}

export function decodeAudio(data: unknown, max: number) {
  if (typeof data !== "string" || !data || data.length > Math.ceil(max / 3) * 4 ||
      !/^[A-Za-z0-9+/]+={0,2}$/u.test(data) || data.length % 4 !== 0) throw new ApiError(422, "invalid_audio_encoding");
  const bytes = Buffer.from(data, "base64");
  if (bytes.length > max) throw new ApiError(413, "audio_size_limit");
  return bytes;
}

/** Mix short boundaries only between chunks, leaving unary provider WAVs untouched. */
export function joinPcm(chunks: Buffer[], trimSilence: boolean) {
  const tracks = chunks.map(chunk => {
    let begin = 0, end = chunk.length;
    let square = 0, audible = 0;
    if (trimSilence) {
      while (begin + 2 < end && Math.abs(chunk.readInt16LE(begin)) < 100) begin += 2;
      while (end - 2 > begin && Math.abs(chunk.readInt16LE(end - 2)) < 100) end -= 2;
      begin = Math.max(0, begin - 480);
      end = Math.min(chunk.length, end + 480);
    }
    for (let i = begin; i < end; i += 2) {
      const sample = chunk.readInt16LE(i);
      if (Math.abs(sample) < 300) continue;
      square += sample * sample;
      audible++;
    }
    return { pcm: chunk.subarray(begin, end), level: audible ? Math.sqrt(square / audible) : 0 };
  });
  const levels = tracks.map(item => item.level).filter(value => value > 0).sort((a,b) => a-b);
  const target = levels[Math.floor(levels.length / 2)] ?? 0;
  const out = Buffer.alloc(tracks.reduce((sum, item) => sum + item.pcm.length, 0));
  let offset = 0;
  for (const { pcm, level } of tracks) {
    const gain = level && target ? Math.max(0.75, Math.min(1.35, target / level)) : 1;
    const overlap = 2 * Math.floor(Math.min(288, pcm.length / 2, offset / 2) / 2);
    for (let i = 0; i < pcm.length; i += 2) {
      let value = pcm.readInt16LE(i) * gain;
      const pos = offset - overlap + i;
      if (i < overlap) {
        const mix = (i + 2) / overlap;
        value = out.readInt16LE(pos) * (1 - mix) + value * mix;
      }
      out.writeInt16LE(Math.max(-32768, Math.min(32767, Math.round(value))), pos);
    }
    offset += pcm.length - overlap;
  }
  return out.subarray(0, offset);
}
