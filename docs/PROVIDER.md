# Connecting a speech service

For phone-only narration, choose **Gemini (direct)** and enter a Gemini Developer API key in the app. The following setup applies to the separate **Cloud provider** option. The included TypeScript backend uses the existing HTTPS proxy contract. Follow the [backend runbook](../backend/README.md) and [OpenAPI contract](openapi.yaml).

In Android, enter the HTTPS URL ending in `/api/v1/` and the short-lived user access token in **Settings → Speech provider**, then select **Online AI**. An empty URL uses the local device demo. Use **Offline** to select installed Android voices explicitly. If a token expires during a queued render, apply a valid token and submit a new render from the saved project. Queued jobs retain the endpoint and credential revision originally approved by the user.

For development, an untracked `local.properties` entry may supply a public endpoint:

```properties
speech.proxy.url=https://speech.example.org/api/v1/
```

The URL is visible in the APK. Android stores the user token in Android Keystore and restricts it to the saved HTTPS origin and path. Redirects are disabled. Store Gemini credentials in the backend environment.

## Compatibility

The Android proxy consumes authorized voice IDs, supported language tags and advertised presets, request-length limits and formats. It uses `Idempotency-Key` per queued segment and preserves the API’s queued, running, ready, failed, and cancelled states. The included backend offers PCM WAV at 24 kHz. Third-party proxies already supporting MP3 may still advertise that format.

The editor sends its already-prepared transcript. Standalone API clients can request server-side preparation and use versioned server pronunciation dictionaries. The two preparation paths should not be run on the same transcript. Language and persona limitations should be reviewed with the original combinations users intend to narrate.

Preview is a temporary render in the **Voices** list. It uses the selected voice and a fixed language-appropriate sample. The preview and project playback share Android audio focus, and previews stop on leaving the catalog or sending the app to the background.
