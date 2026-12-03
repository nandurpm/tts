# Speech backend

Use Node.js 24 with npm. The server listens on `127.0.0.1` and exposes `/api/v1/`. Run one server process per SQLite database and audio directory.

```sh
npm ci
cp .env.example .env
npm test
npm start
```

Mock mode starts when `ENABLE_MOCK_PROVIDER=true` and a Gemini key is absent. Its voice returns a short WAV tone to exercise the job workflow. Local development may run without a token. Android still requires HTTPS, so use a trusted HTTPS reverse proxy for device testing.

## Live Gemini

Set `GEMINI_API_KEY` in the backend environment, set `TTS_PROVIDER=gemini` and disable mock fallback with `ENABLE_MOCK_PROVIDER=false`. Use a key for the intended Gemini Developer API project. The runtime calls the official Google API at `generativelanguage.googleapis.com`. AI Studio is used to obtain the key and inspect model access and billing.

The default model is `gemini-3.8-flash-tts`. `GEMINI_TTS_MODEL` changes the configured TTS model and `GEMINI_VOICE` orders the corresponding default catalog voice first. Verify alternative model availability and voice compatibility. The API offers 24 kHz WAV and preserves complete single-passage WAV responses. MP3 remains available with ElevenLabs or a compatible third-party Android proxy.

For live validation, use the same Tamil, English and mixed paragraphs with the chosen voice. Compare editor text, prepared text, spoken dates/technical names, voice consistency, playback and export. Code-switching and accent metadata remain pending listening verification. The speech endpoint maps style into structured metadata. It does not insert style instructions into the script or send artificial context as spoken text.

## HTTPS and credentials

For production set `NODE_ENV=production`, `REQUIRE_AUTH=true` and a random `AUTH_SECRET` of at least 32 bytes. Configure a trusted reverse proxy to terminate HTTPS and forward to the loopback port. Disable request-body and authorization-header logging at the proxy. Allow a JSON body up to the configured combined audio size after base64 encoding plus 4096 bytes if enabling replication.

Operators can issue a short-lived user JWT with a stable opaque user ID:

```sh
npm run token -- user-123 3600
```

Paste the user token and HTTPS `/api/v1/` URL into Android. The backend validates the token’s signature, issuer, audience, issued-at and expiry fields. The CLI uses a shared backend signing secret. An operator should provision and deliver tokens securely. An external identity-provider sign-in screen and individual-token revocation are outside this implementation. Choose short expirations and rotate the signing secret to invalidate all outstanding tokens. Gemini keys, signing secrets and the backend environment are excluded from the source archive.

## Replication and retention

Enable `ENABLE_VOICE_REPLICATION=true` and `GEMINI_REPLICATION_PAID_PROJECT_CONFIRMED=true` only after verifying the API project is paid and supported in your region. The backend also probes the official Voices endpoint and disables the feature on known access failures. A visibility probe does not establish that an individual creation will pass Google verification. The backend shows processing until Google confirms a usable provider voice ID.

Use two authentic 16-bit PCM WAV recordings from the same adult speaker. The reference is 10–30 seconds. The separate 2–60 second consent recording must contain the supported statement from [Google’s replication guide](https://aistudio.google.com/docs/voice-replication). Audio remains in process memory during submission. The database stores consent timestamps and private provider IDs, with only opaque app IDs in Android responses. Deleting a voice calls Google first. For longer API requests, the backend applies bounded gain matching and short boundary crossfades. `TRIM_STITCHED_SILENCE=true` trims quiet edges in multi-part responses. Android also supports optional peak normalization. The backend supports persistent replicated profiles and does not expose stateless voice keys.

SQLite stores job metadata and queued transcripts. Terminal jobs clear their stored request payload. Expired audio is removed during startup and periodic cleanup. Use `DELETE /api/v1/account-data` with the user's token and `Confirm-Account-Data-Deletion: true` to remove server-side speech jobs, files, dictionaries and replicas. Keep host backups and filesystem permissions aligned with retention requirements. SQLite pages and backups may retain historical bytes until cleaned according to host policy.

See `.env.example` for configuration. Optional `MAX_AUDIO_BYTES`, `MAX_DAILY_AUDIO_BYTES`, and `MAX_DAILY_TEXT_CHARS` tighten quotas. `DATABASE_URL` is a SQLite path or file URL, not a remote database URI. Active jobs interrupted by a process restart become failed rather than resubmitting a possibly billable request. Queued jobs resume. Configure storage and process supervision before exposing an Internet endpoint.

## Troubleshooting

- **401** · Replace an expired or invalid backend access token in Android.
- **404** · Check the endpoint path and user account. Another user's resources also return 404.
- **429** · Check backend quotas or your provider rate limits.
- **Replication unavailable** · Check live mode, model, project billing, region, and replication configuration. Use the offline or mock provider while configuring the account.
