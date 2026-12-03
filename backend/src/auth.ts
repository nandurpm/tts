import { createHmac, timingSafeEqual } from "node:crypto";
import { pathToFileURL } from "node:url";
import { ApiError, config, type Config } from "./config.js";

const issuer = "tamil-voice-studio";
const audience = "tvs-android";
const maxAge = 86400;
const subjectPattern = /^[A-Za-z0-9][A-Za-z0-9_.@-]{0,79}$/u;
const jwtPrefix = Buffer.from(JSON.stringify({ alg: "HS256", typ: "JWT" })).toString("base64url");
const sign = (secret: string, body: string) => createHmac("sha256", secret).update(body).digest();

export function issueToken(secret: string, sub: string, seconds = 3600, now = Math.floor(Date.now() / 1000)) {
  if (Buffer.byteLength(secret) < 32 || !subjectPattern.test(sub) || !Number.isInteger(seconds) || seconds < 1 || seconds > maxAge) {
    throw new Error("Invalid signing secret, user ID or token lifespan");
  }
  const claims = Buffer.from(JSON.stringify({ sub, iss: issuer, aud: audience, iat: now, exp: now + seconds })).toString("base64url");
  const body = `${jwtPrefix}.${claims}`;
  return `${body}.${sign(secret, body).toString("base64url")}`;
}

export function userFor(settings: Config, auth?: string, now = Math.floor(Date.now() / 1000)): string {
  if (!settings.requireAuth && !auth) return "local-development-user";
  try {
    const [header, encoded, sig, extra] = auth?.startsWith("Bearer ") ? auth.slice(7).split(".") : [];
    if (header !== jwtPrefix || !encoded || !sig || extra !== undefined || Buffer.byteLength(settings.authSecret) < 32) throw Error();
    const check = sign(settings.authSecret, `${header}.${encoded}`);
    const candidate = Buffer.from(sig, "base64url");
    if (candidate.length !== check.length || !timingSafeEqual(candidate, check)) throw Error();
    const { sub, iss, aud, iat, exp } = JSON.parse(Buffer.from(encoded, "base64url").toString());
    if (typeof sub !== "string" || !subjectPattern.test(sub) || iss !== issuer || aud !== audience ||
        !Number.isInteger(iat) || !Number.isInteger(exp) || exp <= now || iat > now + 30 || exp <= iat || exp - iat > maxAge) throw Error();
    return sub;
  } catch {
    throw new ApiError(401, "authentication_required");
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    console.log(issueToken(config().authSecret, process.argv[2] ?? "", Number(process.argv[3] ?? 3600)));
  } catch (error) {
    console.error(error instanceof Error ? error.message : "Cannot issue token");
    process.exitCode = 1;
  }
}
