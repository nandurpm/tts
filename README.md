# Tamil Voice Studio

Native Android speech authoring for Tamil, English and mixed scripts. Open **TamilVoiceStudio** (the directory containing `settings.gradle.kts`) in Android Studio. The default installation can synthesize speech using compatible voices installed on the phone. It has no cloud account dependency.

## Build and install

Use Android Studio Panda 3 Patch 1 or later with a compatible JDK (17 or later), Android SDK Platform 37 and Build Tools 36.0.0. Minimum device API is 26. A first build needs internet access to Google's Maven repository, Maven Central and the Gradle distribution server.

```sh
./gradlew assembleDebug testDebugUnitTest
./gradlew connectedDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On Windows use `gradlew.bat`. The wrapper selects Gradle 9.3.1. Use Android Studio's **Generate Signed Bundle / APK** with your own durable signing identity for distribution. A debug signing identity is for evaluation. To build a separate app that installs alongside the original, add `-PsideBySide=true` to `assembleDebug`. That flag uses the original v1.1.0 preview package. An in-place update also requires the signing key used by that installation. The v1.3.1 APK distributed with this update uses that same package and certificate.

## Make your first recording

1. Open **Create**. If prompted, open **Voice settings**, select your device's TTS engine, open its voice data settings and install Tamil (India) and English. Menu names depend on the Android manufacturer. Return and tap **Refresh**. If the engine offers only network voices, try an engine with downloadable language packs.
2. Choose **Offline**, **Mixed**, and **Samples → Tamil-English conversation**. Open **Voices** and tap **Play sample** to listen before tapping **Select**. The audition plays in the list and leaves the editor and project history unchanged.
3. Use **Editor tools → Prepare text** to preview exactly what will be spoken. In the pronunciation dictionary, try mapping `relay` to `ரிலே`. Underlined terms have saved dictionary rules. Known delivery tags such as `<curious>` and `[excited]` are excluded before synthesis.
4. Tap **Generate speech**. The worker creates a local recording and reports progress. Completed takes can be played, exported using Android's system file picker or shared through the Android Sharesheet.
5. For a correction, choose **Render a section**, select a sentence or paragraph, and generate a separate take. To produce a complete edited script, edit the text and generate it again. WAV generation reuses eligible unchanged segments from a private cache.

## Modes and voice quality

| Mode | Behavior |
| --- | --- |
| Offline | Discovers installed non-network Tamil and English voices in Android's selected TTS engine. Converts mixed scripts into runs and chooses a matching installed voice for each. Missing language data is surfaced in setup. |
| Online AI, empty proxy URL | Clearly labeled **Local demo**. Uses installed device voices through the same background render and playback workflow. No external request or AI-quality claim. |
| Online AI, configured HTTPS backend | Fetches Gemini or mock voices through the proxy contract. The app asks before sending the transcript or a fixed audition sample. Gemini renders 24 kHz WAV. |
| Online AI, Gemini (direct) | Connects directly to Google with a Gemini Developer API key saved in Settings. Uses Gemini 3.8 Flash TTS and 24 kHz WAV. |
| Online AI, ElevenLabs | Uses Eleven v3 and the voices available in your ElevenLabs account, including instant clones. Supports 24 kHz WAV and short 44.1 kHz MP3 takes, subject to account access. |
| Auto | Chooses the online catalog on a validated connection and the offline catalog otherwise. Each queued job retains the provider and endpoint that were selected at submission. |

Voice naturalness, engine voices, accents, network requirements and supported expression controls vary. Device engines implement rate and pitch differently. Cross-language runs can change voice identity. Naturalness, emotional accuracy and pronunciation require listening tests with the intended voice.

## Cloud narration and voice cloning

For phone-only use, go to **Settings → Speech provider → Gemini (direct)**, paste your Gemini API key and tap **Apply**. The voice service is selected and **Online AI** is activated. For a separate managed setup, use the [included speech backend](backend/README.md). Select **Cloud provider** and enter its HTTPS `/api/v1/` URL and your backend user token. In **Voices**, tap **Play sample** on each candidate. Voices use the same Tamil–English audition where supported. For a CircuitScope-style take, try **Charon**, **Documentary**, and **Curious** after selecting the voice.

Google AI Pro and Gemini Developer API access have separate usage and billing. API keys are created in [Google AI Studio](https://aistudio.google.com/api-keys). Both Gemini modes use the official Gemini API. Gemini (direct) keeps the key encrypted on the phone. Cloud provider keeps the key on the backend. Gemini voice replication requires an eligible paid API project, a supported model, and separate authentic reference and consent WAV recordings from the same adult speaker. Open **Settings → Speech provider → Gemini voice replication** to manage uploads for your account. It stays disabled in mock mode and when the project has not been configured for replication.

For ElevenLabs, save a key with Text to Speech permission. Enable Voices Read to load your account catalogue, or enter a Voice ID from your account for speech with a restricted key. The app shows separate errors for rejected keys, missing permissions, unavailable voices and depleted credits.

To clone a voice in **Settings → Speech provider → ElevenLabs**, use a key with voice-read, voice-write and text-to-speech permissions plus an account with Instant Voice Cloning access. Tap **Clone a voice**, pick one clean recording of a single speaker and confirm you own or have permission to clone that voice before uploading. Aim for about one minute of dry Tamil speech. The app accepts WAV, MP3 and M4A between 10 seconds and 3 minutes, up to 10 MB. The clone is created in your ElevenLabs account and appears in its voice catalog. If ElevenLabs requires verification, finish it in your account and refresh **Voices**. Manage or delete cloud clones through ElevenLabs.

## Audio, storage and performance

* WAV takes accept mono/stereo 8-bit or 16-bit integer PCM. The renderer downmixes and resamples each segment to 24 kHz mono, adds configured silence, and writes one RIFF header. Optional peak normalization provides at most 4× gain. This is level normalization, not loudness mastering.
* Each recorded WAV segment has measured start/end offsets for highlighting and paragraph navigation. The player displays an envelope sampled from the actual WAV. It uses Media3, audio focus, a media session, background notification, headphone-disconnect handling and a periodically written playback bookmark.
* MP3 is enabled with ElevenLabs or when the proxy advertises it. It is delivered directly in one bounded request. Multi-part rendering, local pauses, waveform and sentence timing use WAV. No lossy-to-lossy conversion is performed.
* Cloud WAV renders group nearby sentences within a paragraph for smoother flow. Setting custom before or after pauses returns to sentence-by-sentence rendering. Use WAV for longer scripts and local peak normalization.
* The script limit is 80,000 UTF-16 code units. Long scripts are split on sentence and paragraph boundaries and then near word boundaries. Prepared text is rendered in order. Per-response size and final WAV size are bounded.
* Room stores project metadata, original and normalized text, settings and immutable generation records. Rendered audio lives under private `files/audio`. A single output becomes visible only after it is complete. The segment cache is separate from projects and is trimmed to 96 MiB after successful WAV rendering. Removing a project removes its own output.
* The editor auto-saves locally. Manual saves and generations create history entries. Favorites, defaults, theme and language persist locally. Use **Settings → Generation defaults** after choosing your preferred mode, voice and delivery settings.
* Number expansion supports Indian grouping, integers, decimals, rupees, percentages, ISO dates and day/month/year dates. Long digit strings and leading zeroes are spoken digit by digit. Technical transliteration is dictionary-based. Review ambiguous identifiers, phone formats and proper nouns using the normalized preview. The language detector identifies script, not transliterated Tamil typed in Latin script.

## Source map

| Path under app/src/main/java/studio/tamil/voice | Responsibility |
| --- | --- |
| domain/ | Pure language preparation, segmentation, provider contracts, capabilities, controls and filtering |
| data/ | Room, flows, DataStore and validated connectivity |
| speech/ | Android TTS lifecycle, Retrofit proxy adapter, WorkManager rendering and cache |
| audio/ | PCM assembly and Media3 playback service |
| ui/ | Compose navigation, input, voices, projects, settings, accessible playback and document actions |
| StudioViewModel.kt | Editing state, catalog selection, persistence and render scheduling |

## Privacy and distribution

See [provider configuration](docs/PROVIDER.md) and [the API contract](docs/openapi.yaml). No API key is embedded in the build. Android Keystore encrypts the endpoint-bound backend token and optional ElevenLabs key. Direct Gemini keys are encrypted by Android Keystore and sent to Google over HTTPS. Cloud provider keeps its Gemini key on the backend. No cleartext fallback or certificate bypass is enabled. Selected projects and cached segments may contain confidential speech. Android's app sandbox protects them, backup is disabled, and exporting shares the selected file with its destination. The TTS engine is a separate component operated by its publisher.

Use the app's **Delete all projects** and **Clear audio cache** to remove recordings. Clear app storage in system settings to remove its dictionary, preferences and other application data as well. Android document exports and copies shared with other apps have independent lifetimes.

The test APK contains a fixture TTS engine that produces PCM to exercise the Android service boundary. It is excluded from the application. Run instrumented tests on a dedicated test device because they temporarily select this engine and write test projects. Restore is performed in test teardown. See [verification](docs/VERIFICATION.md) for the checks actually run and the remaining device-specific checks.

