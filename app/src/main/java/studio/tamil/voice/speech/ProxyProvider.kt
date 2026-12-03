package studio.tamil.voice.speech

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.*
import retrofit2.Retrofit
import retrofit2.http.*
import studio.tamil.voice.domain.*

interface SpeechApi {
    @Streaming @GET("voices") suspend fun voices(): ResponseBody

    @Streaming
    @POST("speech/generate")
    suspend fun generate(
        @Header("Idempotency-Key") key: String,
        @Body body: RequestBody,
    ): ResponseBody

    @Streaming @GET("speech/{id}/status") suspend fun status(@Path("id") id: String): ResponseBody

    @Streaming
    @GET("speech/{id}/download")
    suspend fun download(@Path("id") id: String): ResponseBody

    @Streaming @GET("capabilities") suspend fun capabilities(): ResponseBody
    @Streaming @GET("replicated-voices") suspend fun replicas(): ResponseBody
    @Streaming @POST("replicated-voices") suspend fun replicate(@Body body: RequestBody): ResponseBody
    @DELETE("replicated-voices/{id}") suspend fun removeReplica(@Path("id") id: String): retrofit2.Response<Void>

    @DELETE("speech/{id}") suspend fun cancel(@Path("id") id: String): retrofit2.Response<Void>
}

/**
 * Catalog, previews and queued renders share credentials scoped to a canonical HTTPS endpoint.
 */
@javax.inject.Singleton
class CloudProviders @javax.inject.Inject constructor(
    private val keys: studio.tamil.voice.data.VoiceKeys,
) {
    private val client = ProxyProvider.defaultClient()

    // Paid requests are never retried by the transport after a connection failure.
    private val directClient = client.newBuilder()
        .retryOnConnectionFailure(false)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(150, TimeUnit.SECONDS)
        .build()

    fun revision(endpoint: String) = keys.revision(tokenScope(endpoint))

    fun saveToken(endpoint: String, token: String) {
        keys.save(tokenScope(endpoint), token)
    }

    private fun tokenScope(endpoint: String) = "proxy." + hash(ProxyProvider.endpoint(endpoint))

    fun at(route: String): ProxyProvider {
        val endpoint = proxyAddress(route)
        val revision = route.substringAfter('|', "")
        val scopedClient = if (revision.isEmpty()) client else client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val base = ProxyProvider.endpoint(endpoint).toHttpUrl()
            check(request.url.scheme == base.scheme && request.url.host == base.host &&
                request.url.port == base.port && request.url.encodedPath.startsWith(base.encodedPath))
            val token = try { keys.read(tokenScope(endpoint), revision) }
            catch (_: IllegalStateException) { throw ProxyCredentialsException() }
            chain.proceed(request.newBuilder().header("Authorization", "Bearer $token").build())
        }.build()
        return ProxyProvider(endpoint, scopedClient)
    }

    internal fun eleven(revision: String) = ElevenVoices(keys.read(ELEVEN, revision), directClient)

    fun provider(name: String, endpoint: String): SpeechProvider = when (name) {
        ELEVEN -> ElevenVoices(keys.read(ELEVEN, endpoint.substringBefore('|')), directClient,
            manualVoiceId = endpoint.substringAfter('|', ""))
        GEMINI -> GeminiVoices(keys.read(GEMINI, endpoint), directClient)
        else -> at(endpoint)
    }
}

internal class ProxyCredentialsException : java.io.IOException()
fun proxyAddress(route: String) = route.substringBefore('|')

data class ReplicaVoice(val id: String, val name: String, val status: String, val error: String)

private fun ResponseBody.boundedJson(): JSONObject {
    val source = source()
    require(!source.request(1_048_577)) { "provider_failed" }
    return JSONObject(source.readUtf8())
}

class ProxyProvider(endpoint: String, client: OkHttpClient = defaultClient()) : SpeechProvider {
    companion object {
        fun defaultClient() =
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .callTimeout(75, TimeUnit.SECONDS)
                .build()

        fun endpoint(raw: String): String {
            require('|' !in raw)
            val u = raw.trim().trimEnd('/').toHttpUrl()
            require(
                u.isHttps &&
                    u.username.isEmpty() &&
                    u.password.isEmpty() &&
                    u.query == null &&
                    u.fragment == null
            )
            return u.toString().trimEnd('/') + "/"
        }
    }

    private val api =
        Retrofit.Builder()
            .baseUrl(endpoint(endpoint))
            .client(client)
            .build()
            .create(SpeechApi::class.java)

    override fun supportsOfflineMode() = false

    private fun JSONObject.items(key: String): List<String> =
        optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()

    override suspend fun listVoices(): List<Voice> {
        val all = api.voices().use { it.boundedJson().getJSONArray("voices") }
        return (0 until all.length()).mapNotNull { i ->
            val v = all.getJSONObject(i)
            val c = v.getJSONObject("capabilities")
            val formats = c.items("formats").intersect(setOf("wav", "mp3"))
            if (formats.isEmpty()) return@mapNotNull null
            Voice(
                    v.getString("id"),
                    v.getString("name"),
                    v.items("languages").toSet(),
                    v.getString("provider"),
                    false,
                    ProviderCapabilities(
                        Control.entries.filter { it.wire in c.items("controls") }.toSet(),
                        c.items("emotions"),
                        c.items("styles"),
                        formats,
                        c.getInt("maxChars").coerceAtMost(12000),
                    ),
                    v.optString("description"),
                    v.optString("accent"),
                    v.optString("ageStyle"),
                    v.optString("limitations"),
                    if (v.has("quality")) v.optInt("quality") else null,
                    v.optString("tamilQuality"),
                    c.items("styles"),
                )
                .takeIf { it.caps.maxChars >= 32 }
        }
    }

    suspend fun replicationAvailable() =
        api.capabilities().use { it.boundedJson().optBoolean("voiceReplicationAvailable") }

    suspend fun replicas(): List<ReplicaVoice> = api.replicas().use { response ->
        val items = response.boundedJson().getJSONArray("voices")
        (0 until items.length()).map { index ->
            val item = items.getJSONObject(index)
            ReplicaVoice(item.getString("id"), item.getString("name"), item.getString("status"),
                item.optString("errorCode").takeUnless { item.isNull("errorCode") }.orEmpty())
        }
    }

    suspend fun replicate(name: String, reference: ByteArray, consent: ByteArray) {
        val encoding = java.util.Base64.getEncoder()
        val body = JSONObject().put("name", name).put("consentConfirmed", true)
            .put("referenceWav", encoding.encodeToString(reference))
            .put("consentWav", encoding.encodeToString(consent))
            .toString().toRequestBody("application/json".toMediaType())
        api.replicate(body).use { require(it.boundedJson().getString("id").isNotBlank()) }
    }

    suspend fun removeReplica(id: String) {
        val response = api.removeReplica(id)
        if (!response.isSuccessful) throw retrofit2.HttpException(response)
    }

    override suspend fun generateSpeech(request: SpeechRequest, destination: File): SpeechResponse {
        val caps = request.voice.caps
        val exp = request.expression
        val body =
            JSONObject()
                .apply {
                    put("text", request.text)
                    put("language", request.language)
                    put("voiceId", request.voice.id)
                    put("outputFormat", request.format)
                    put("sampleRate", 24000)
                    put("prepared", true)
                    put(
                        "expression",
                        JSONObject().apply {
                            if (exp.emotion in caps.emotions) put("emotion", exp.emotion)
                            if (exp.style in caps.styles) put("style", exp.style)
                            caps.controls
                                .filterNot {
                                    it in setOf(Control.Before, Control.After, Control.Paragraph)
                                }
                                .forEach { put(it.wire, exp[it].toDouble()) }
                        },
                    )
                }
                .toString()
                .toRequestBody("application/json".toMediaType())
        val id = api.generate(request.requestId, body).use { it.boundedJson().getString("id") }
        require(id.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        var success = false
        try {
            withTimeout(150000) {
                var ready = false
                while (!ready) {
                    val status = api.status(id).use { it.boundedJson() }
                    when (status.getString("status")) {
                        "ready" -> ready = true
                        "queued",
                        "running" -> delay(800)
                        else -> error(when (status.optString("errorCode")) {
                            "daily_audio_limit", "daily_text_limit", "rate_limit" -> "rate"
                            "provider_timeout" -> "timeout"
                            "audio_size_limit" -> "audio_limit"
                            "voice_unavailable" -> "missing_voice"
                            else -> "provider_failed"
                        })
                    }
                }
                api.download(id).use { response ->
                    require(response.contentLength() <= 24L * 1024 * 1024) { "audio_limit" }
                    response.byteStream().use { source ->
                        destination.outputStream().use { output ->
                            val buffer = ByteArray(32768)
                            var total = 0
                            while (true) {
                                ensureActive()
                                val n = source.read(buffer)
                                if (n < 0) break
                                total += n
                                require(total <= 24 * 1024 * 1024)
                                output.write(buffer, 0, n)
                            }
                            require(total > 0)
                        }
                    }
                }
            }
            success = true
            return SpeechResponse(destination, request.format)
        } finally {
            if (!success)
                withContext(NonCancellable) {
                    withTimeoutOrNull(3500) { runCatching { api.cancel(id) } }
                }
        }
    }
}
