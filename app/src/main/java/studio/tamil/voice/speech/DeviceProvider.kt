package studio.tamil.voice.speech

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.Closeable
import java.io.File
import java.util.UUID
import kotlin.math.pow
import kotlinx.coroutines.*
import studio.tamil.voice.domain.*

/**
 * Instance ownership is scoped to a catalog query or one render. Engine calls are serialized by the
 * caller.
 */
class DeviceProvider private constructor(private val tts: TextToSpeech, private val mock: Boolean) :
    SpeechProvider, Closeable {
    companion object {
        suspend fun open(ctx: Context, mock: Boolean = false): DeviceProvider {
            val ready = CompletableDeferred<Int>()
            var engine: TextToSpeech? = null
            try {
                withContext(Dispatchers.Main.immediate) {
                    engine = TextToSpeech(ctx.applicationContext) { ready.complete(it) }
                }
                check(withTimeout(10000) { ready.await() } == TextToSpeech.SUCCESS) {
                    "missing_engine"
                }
                return DeviceProvider(checkNotNull(engine), mock)
            } catch (t: Throwable) {
                engine?.shutdown()
                throw t
            }
        }
    }

    private val installed by lazy {
        val languageData = mutableMapOf<java.util.Locale, Boolean>()
        tts.voices.orEmpty().filter {
            !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() &&
                it.locale.language in setOf("ta", "en") &&
                languageData.getOrPut(it.locale) {
                    tts.isLanguageAvailable(it.locale) >= TextToSpeech.LANG_AVAILABLE
                }
        }
    }

    override fun supportsOfflineMode() = true

    override suspend fun listVoices() =
        installed
            .sortedBy { it.name }
            .map {
                Voice(
                    it.name,
                    it.name,
                    setOf(it.locale.toLanguageTag()),
                    if (mock) "Demo · device TTS" else (tts.defaultEngine ?: "Android TTS"),
                    true,
                    ProviderCapabilities(
                        setOf(Control.Speed, Control.Pitch),
                        maxChars = minOf(1800, TextToSpeech.getMaxSpeechInputLength()),
                    ),
                    accent = it.locale.displayName,
                    quality = it.quality,
                )
            }

    override suspend fun generateSpeech(request: SpeechRequest, destination: File): SpeechResponse {
        val voices = installed
        val chosen =
            voices.firstOrNull {
                it.name == request.voice.id && it.locale.language == request.language
            }
                ?: voices
                    .filter { it.locale.language == request.language }
                    .maxByOrNull { it.quality }
                ?: error("missing_voice")
        check(
            tts.setVoice(chosen) == TextToSpeech.SUCCESS &&
                tts.voice?.isNetworkConnectionRequired == false
        ) {
            "missing_voice"
        }
        check(tts.setSpeechRate(request.expression[Control.Speed]) == TextToSpeech.SUCCESS)
        check(
            tts.setPitch(2.0.pow(request.expression[Control.Pitch] / 12.0).toFloat()) ==
                TextToSpeech.SUCCESS
        )
        val done = CompletableDeferred<Unit>()
        val id = UUID.randomUUID().toString()
        tts.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    if (id == utteranceId) done.complete(Unit)
                }

                @Deprecated("Platform callback")
                override fun onError(utteranceId: String?) {
                    if (id == utteranceId)
                        done.completeExceptionally(IllegalStateException("tts_failed"))
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (id == utteranceId) done.cancel()
                }
            }
        )
        try {
            check(
                tts.synthesizeToFile(request.text, Bundle(), destination, id) ==
                    TextToSpeech.SUCCESS
            ) {
                "tts_failed"
            }
            withTimeout(120000) { done.await() }
            return SpeechResponse(destination, "wav")
        } finally {
            if (!done.isCompleted) {
                tts.stop()
                done.cancel()
            }
        }
    }

    override fun close() {
        tts.stop()
        tts.shutdown()
    }
}
