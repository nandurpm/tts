package studio.tamil.voice.speech

import java.io.File
import java.io.IOException
import java.util.Base64
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import studio.tamil.voice.audio.Wave
import studio.tamil.voice.audio.writePcmWave
import studio.tamil.voice.domain.*

const val GEMINI = "gemini"
const val ELEVEN = "eleven"
internal fun elevenStability(value: Float): Float = when {
    value < 25 -> 0f
    value < 75 -> 50f
    else -> 100f
}

fun directVoice(provider: String) = provider == ELEVEN || provider == GEMINI
fun onlineVoice(provider: String) = provider == "proxy" || directVoice(provider)
const val MAX_SAMPLE_BYTES = 10 * 1024 * 1024
private const val MAX_AUDIO_BYTES = 24 * 1024 * 1024
private val languages = setOf("ta-IN", "en-IN")
internal val providerVoiceId = Regex("[A-Za-z0-9_-]{1,128}")
private val jsonType = "application/json".toMediaType()

internal class VoiceHttpException(val status: Int, val reason: String = "") : IOException()

private fun Response.providerError(): VoiceHttpException {
    val details = runCatching { JSONObject(peekBody(16_384).string()) }.getOrNull()
    val legacy = details?.optJSONObject("detail")
    val error = details?.optJSONObject("error")
    val info = error?.optJSONArray("details")
    val rpcReason = info?.let { items ->
        (0 until items.length()).asSequence().mapNotNull { items.optJSONObject(it) }
            .firstOrNull { it.optString("@type").endsWith("google.rpc.ErrorInfo") }?.optString("reason")
    }
    val reason = sequenceOf(legacy?.optString("code"), legacy?.optString("status"),
        rpcReason, error?.optString("code"), details?.optString("code"), error?.optString("status"),
        error?.optString("type"), details?.optString("type"))
        .filterNotNull().firstOrNull { it.matches(Regex("[A-Za-z][A-Za-z0-9_]{1,63}")) }.orEmpty().lowercase()
    return VoiceHttpException(code, reason)
}

internal class VoiceTransport(private val client: OkHttpClient) {
    suspend fun body(request: Request, maxBytes: Int): ByteArray =
        suspendCancellableCoroutine { result ->
            val call = client.newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val bytes = try {
                        response.use {
                            if (!it.isSuccessful) throw it.providerError()
                            val source = it.body?.source() ?: error("provider_failed")
                            val data = Buffer()
                            while (data.size <= maxBytes) {
                                val count = source.read(data, minOf(8192, maxBytes + 1L - data.size))
                                if (count == -1L) break
                            }
                            require(data.size in 1..maxBytes.toLong()) { "audio_limit" }
                            data.readByteArray()
                        }
                    } catch (error: Exception) {
                        result.resumeWithException(error)
                        return
                    }
                    result.resume(bytes)
                }
            })
        }

    suspend fun json(request: Request, maxBytes: Int = 1_048_576) =
        JSONObject(body(request, maxBytes).toString(Charsets.UTF_8))
}

internal class GeminiVoices(
    private val key: String,
    client: OkHttpClient,
    private val endpoint: HttpUrl = "https://generativelanguage.googleapis.com/".toHttpUrl(),
) : SpeechProvider {
    private val transport = VoiceTransport(client)
    private val model = "gemini-3.8-flash-tts"
    private val caps = ProviderCapabilities(
        emptySet(), listOf("Neutral", "Curious", "Excited", "Calm", "Serious"),
        listOf("Conversational", "Documentary", "Educational"), maxChars = 1800,
    )

    override fun supportsOfflineMode() = false

    override suspend fun listVoices() = listOf(
        "Charon" to "Informative",
        "Puck" to "Upbeat",
        "Kore" to "Firm",
        "Aoede" to "Breezy",
    ).map { (id, description) ->
        Voice(id, id, languages, "Gemini 3.8 Flash TTS", false, caps, description = description)
    }

    override suspend fun generateSpeech(request: SpeechRequest, destination: File): SpeechResponse {
        val delivery = when (request.language) {
            "en" -> "Use clear Indian English."
            else -> "Use conversational Tamil Nadu pronunciation. Preserve and pronounce English technical terms naturally."
        }
        val expression = request.expression
        val style = listOf(expression.style.takeIf { it in caps.styles },
            expression.emotion.takeIf { it in caps.emotions && it != "Neutral" })
            .filterNotNull().joinToString(", ")
        val direction = "$delivery Clear articulation, natural pauses and steady pacing. " +
            "Dry, spoken voice only, without music, effects, or added words. Delivery: ${style.ifEmpty { "Conversational" }}."
        val transcript = JSONObject().put("type", "text").put("text", request.text).put(
            "annotations",
            JSONArray().put(JSONObject().put("type", "speech_metadata").put("style", direction)),
        )
        val payload = JSONObject()
            .put("model", model)
            .put("store", false)
            .put("input", JSONArray().put(JSONObject().put("type", "user_input")
                .put("content", JSONArray().put(transcript))))
            .put("response_format", JSONObject().put("type", "audio"))
            .put("generation_config", JSONObject().put("speech_config",
                JSONArray().put(JSONObject().put("voice", request.voice.id))))
        val audio = try {
            val response = post("v1beta/interactions", payload)
            val steps = response.optJSONArray("steps") ?: JSONArray()
            response.optJSONObject("output_audio") ?:
                (0 until steps.length()).asSequence().map(steps::getJSONObject)
                    .filter { it.optString("type") == "model_output" }
                    .flatMap { step ->
                        val parts = step.optJSONArray("content") ?: JSONArray()
                        (0 until parts.length()).asSequence().map(parts::getJSONObject)
                    }.lastOrNull { it.optString("type") == "audio" }
        } catch (error: VoiceHttpException) {
            // Retry only explicit request/endpoint rejections. A timeout can hide a billed render.
            val compatible = when {
                error.status in setOf(400, 422) &&
                    error.reason in setOf("", "invalid_argument", "failed_precondition", "invalid_request") -> model
                error.status == 404 -> "gemini-3.8-flash-lite-tts"
                else -> throw geminiFailure(error)
            }
            try {
                generateContent(compatible, request, direction)
            } catch (failure: VoiceHttpException) {
                throw geminiFailure(failure)
            }
        } ?: error("gemini_no_audio")
        val bytes = Base64.getDecoder().decode(audio.getString("data"))
        require(bytes.size in 2..MAX_AUDIO_BYTES) { "unsupported_audio" }
        when {
            bytes.size >= 44 && bytes.copyOfRange(0, 4).contentEquals("RIFF".toByteArray()) &&
                bytes.copyOfRange(8, 12).contentEquals("WAVE".toByteArray()) -> destination.writeBytes(bytes)
            audio.optString("mime_type", audio.optString("mimeType")).let { mime ->
                mime.substringBefore(';').lowercase() in setOf("audio/pcm", "audio/l16")
            } -> {
                val mime = audio.optString("mime_type", audio.optString("mimeType"))
                val rate = Regex("""(?i)(?:^|;)\s*rate=(\d+)""").find(mime)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: Wave.RATE
                require(rate in 8000..96000) { "unsupported_audio" }
                writePcmWave(destination, bytes, rate)
            }
            else -> error("unsupported_audio")
        }
        return SpeechResponse(destination, "wav")
    }

    private suspend fun post(path: String, payload: JSONObject) = transport.json(
        Request.Builder().url(requireNotNull(endpoint.resolve(path)))
            .header("x-goog-api-key", key)
            .post(payload.toString().toRequestBody(jsonType)).build(),
        33 * 1024 * 1024,
    )

    private suspend fun generateContent(modelId: String, request: SpeechRequest, direction: String): JSONObject? {
        val part = JSONObject().put("text", request.text)
            .put("speechMetadata", JSONObject().put("style", direction))
        val voice = JSONObject().put("voice", request.voice.id)
        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(part))))
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig", voice)))
        val response = post("v1beta/models/$modelId:generateContent", payload)
        val candidates = response.optJSONArray("candidates") ?: return null
        return (0 until candidates.length()).asSequence().map(candidates::getJSONObject).flatMap { candidate ->
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
            (0 until parts.length()).asSequence().map(parts::getJSONObject)
        }.mapNotNull { it.optJSONObject("inlineData") ?: it.optJSONObject("inline_data") }
            .firstOrNull { it.optString("mimeType", it.optString("mime_type")).startsWith("audio/", true) }
    }

    private fun geminiFailure(error: VoiceHttpException): Exception =
        when {
            error.reason in setOf("api_key_invalid", "invalid_api_key", "unauthenticated", "api_key_service_blocked",
                "api_key_http_referrer_blocked", "api_key_ip_address_blocked") -> error
            error.status in setOf(400, 422) -> IllegalStateException("gemini_request_rejected")
            error.status == 404 -> IllegalStateException("gemini_model_unavailable")
            else -> error
        }

}

internal class ElevenVoices(
    private val key: String,
    client: OkHttpClient,
    private val endpoint: HttpUrl = "https://api.elevenlabs.io/".toHttpUrl(),
    private val manualVoiceId: String = "",
) : SpeechProvider {
    private val transport = VoiceTransport(client)
    private val caps = ProviderCapabilities(
        setOf(Control.Stability), formats = linkedSetOf("wav", "mp3"), maxChars = 2200,
    )

    override fun supportsOfflineMode() = false

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("xi-api-key", key)

    override suspend fun listVoices(): List<Voice> {
        val manualVoice = manualVoiceId.takeIf(providerVoiceId::matches)?.let { id ->
            Voice(id, id, languages, "ElevenLabs · Eleven v3", false, caps,
                description = "Voice added by ID")
        }
        val listed = try {
            loadVoices()
        } catch (error: VoiceHttpException) {
            if (manualVoice == null || error.status !in setOf(401, 403) ||
                error.reason !in setOf("missing_permissions", "insufficient_permissions", "authorization_error")
            ) throw error
            emptyList()
        }
        return if (manualVoice == null || listed.any { it.id == manualVoice.id }) listed
            else listOf(manualVoice) + listed
    }

    private suspend fun loadVoices(): List<Voice> {
        val voices = linkedMapOf<String, Voice>()
        var next = ""
        val tokens = mutableSetOf<String>()
        do {
            val url = endpoint.newBuilder().addPathSegments("v2/voices")
                .addQueryParameter("page_size", "100")
                .apply { if (next.isNotEmpty()) addQueryParameter("next_page_token", next) }
                .build()
            val page = transport.json(request(url).build(), 8 * 1024 * 1024)
            val items = page.getJSONArray("voices")
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val id = item.getString("voice_id")
                if (!providerVoiceId.matches(id)) continue
                val cloned = item.optString("category") in setOf("cloned", "professional")
                val accent = item.optJSONObject("labels")?.optString("accent").orEmpty()
                voices[id] = Voice(
                    id, item.getString("name"), languages, "ElevenLabs · Eleven v3", false, caps,
                    description = if (cloned) "Voice clone" else "",
                    accent = accent,
                    limitation = "Tamil pronunciation depends on the selected voice and its training samples.",
                )
            }
            if (!page.optBoolean("has_more")) break
            next = page.optString("next_page_token")
        } while (next.isNotEmpty() && tokens.add(next) && tokens.size < 20)
        return voices.values.toList()
    }

    override suspend fun generateSpeech(request: SpeechRequest, destination: File): SpeechResponse {
        require(providerVoiceId.matches(request.voice.id))
        val mp3 = request.format == "mp3"
        val url = endpoint.newBuilder().addPathSegments("v1/text-to-speech")
            .addPathSegment(request.voice.id)
            .addQueryParameter("output_format", if (mp3) "mp3_44100_128" else "pcm_24000")
            .build()
        val stability = elevenStability(request.expression[Control.Stability]) / 100.0
        suspend fun synthesize(model: String, outputUrl: HttpUrl): ByteArray {
            val payload = JSONObject().put("text", request.text).put("model_id", model)
            if (model == "eleven_v3") payload.put("voice_settings", JSONObject().put("stability", stability))
            if (request.language in setOf("ta", "en")) payload.put("language_code", request.language)
            return transport.body(
                request(outputUrl).post(payload.toString().toRequestBody(jsonType)).build(), MAX_AUDIO_BYTES,
            )
        }
        var model = "eleven_v3"
        var sampleRate = 24000
        var outputUrl = url
        val bytes = try {
            synthesize(model, outputUrl)
        } catch (error: VoiceHttpException) {
            when {
                error.status in setOf(400, 403, 404, 422) &&
                    error.reason in setOf("model_access_denied", "model_not_found", "invalid_model_id") ->
                    model = "eleven_flash_v2_5"
                !mp3 && error.status in setOf(400, 403, 422) &&
                    error.reason in setOf("invalid_output_format", "output_format_not_supported", "output_format_not_allowed") -> {
                    sampleRate = 16000
                    outputUrl = url.newBuilder().setQueryParameter("output_format", "pcm_16000").build()
                }
                else -> throw error
            }
            synthesize(model, outputUrl)
        }
        if (mp3) destination.writeBytes(bytes) else writePcmWave(destination, bytes, sampleRate)
        return SpeechResponse(destination, request.format)
    }

    suspend fun clone(name: String, sample: ByteArray, extension: String, clean: Boolean): String {
        require(name.isNotBlank() && name.length <= 80)
        require(sample.size in 1..MAX_SAMPLE_BYTES) { "clone_size" }
        val mediaType = when (extension) {
            "wav" -> "audio/wav"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            else -> error("clone_sample")
        }
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("name", name)
            .addFormDataPart("remove_background_noise", clean.toString())
            .addFormDataPart("files", "sample.$extension", sample.toRequestBody(mediaType.toMediaType()))
            .build()
        val url = requireNotNull(endpoint.resolve("v1/voices/add"))
        val response = transport.json(request(url).post(form).build())
        check(!response.optBoolean("requires_verification")) { "clone_verify" }
        return response.getString("voice_id").also { require(providerVoiceId.matches(it)) }
    }
}
