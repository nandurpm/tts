package studio.tamil.voice.speech

import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.work.*
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.json.*
import retrofit2.HttpException
import studio.tamil.voice.audio.Wave
import studio.tamil.voice.data.*
import studio.tamil.voice.domain.*

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WorkerDeps {
    fun dao(): StudioDao

    fun cloud(): CloudProviders
}

fun audioDir(c: Context) = File(c.filesDir, "audio").apply { mkdirs() }

fun segmentDir(c: Context) = File(c.cacheDir, "segments").apply { mkdirs() }

fun retryable(t: Throwable) =
    t is IOException && t !is ProxyCredentialsException ||
        t is TimeoutCancellationException ||
        t is HttpException && (t.code() in 500..599 || t.code() in setOf(408, 429))

fun issue(t: Throwable): String =
    when (t) {
        is ProxyCredentialsException -> "auth"
        is VoiceHttpException -> when (t.reason) {
            "quota_exceeded", "insufficient_credits", "payment_required", "payment_issue" -> "provider_billing"
            "invalid_api_key", "api_key_invalid", "authentication_error", "unauthenticated",
            "api_key_service_blocked", "api_key_http_referrer_blocked", "api_key_ip_address_blocked" -> "provider_key_invalid"
            "missing_permissions", "insufficient_permissions", "authorization_error" -> "provider_permission"
            "voice_not_found", "invalid_voice_id" -> "provider_voice_unavailable"
            "model_access_denied", "model_not_found", "feature_not_available" -> "provider_model"
            "resource_exhausted", "rate_limit_exceeded" -> "rate"
            else -> when (t.status) {
                401 -> "provider_key_invalid"
                403 -> "provider_access"
                402 -> "provider_billing"
                404 -> "provider_model"
                429 -> "rate"
                in 500..599 -> "provider_failed"
                else -> "provider_input"
            }
        }
        is HttpException ->
            when (t.code()) {
                401,
                403 -> "auth"
                429 -> "rate"
                else -> "network"
            }
        is TimeoutCancellationException, is java.net.SocketTimeoutException -> "timeout"
        is IOException -> "network"
        else ->
            t.message?.takeIf {
                it in
                    setOf(
                        "rate",
                        "timeout",
                        "missing_engine",
                        "missing_voice",
                        "audio_limit",
                        "long_mp3",
                        "unsupported_audio",
                        "provider_failed",
                        "gemini_request_rejected",
                        "gemini_model_unavailable",
                        "gemini_no_audio",
                        "tts_failed",
                        "provider_key",
                        "clone_sample",
                        "clone_verify",
                        "clone_size",
                        "file_limit",
                    )
            } ?: "generation_failed"
    }

fun hash(s: String) =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") {
        "%02x".format(it)
    }

class RenderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private val deps =
        EntryPointAccessors.fromApplication(applicationContext, WorkerDeps::class.java)
    private val dao = deps.dao()

    companion object {
        fun schedule(ctx: Context, p: Project) {
            val request =
                OneTimeWorkRequestBuilder<RenderWorker>()
                    .setInputData(workDataOf("id" to p.id))
                    .setConstraints(
                        Constraints.Builder()
                            .apply {
                                if (onlineVoice(p.provider))
                                    setRequiredNetworkType(NetworkType.CONNECTED)
                            }
                            .build()
                    )
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                    .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(p.id, ExistingWorkPolicy.KEEP, request)
        }
    }

    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val id = inputData.getString("id") ?: return@withContext Result.failure()
            val p =
                dao.get(id)?.takeIf { it.status == Status.Queued }
                    ?: return@withContext Result.success()
            val temp = File(applicationContext.cacheDir, "render-" + p.id).apply { mkdirs() }
            val out = File(audioDir(applicationContext), p.id + "." + p.format)
            val pending = File(out.parentFile, out.name + ".part")
            var device: DeviceProvider? = null
            try {
                val provider: SpeechProvider =
                    if (onlineVoice(p.provider)) deps.cloud().provider(p.provider, p.endpoint)
                    else
                        DeviceProvider.open(applicationContext, p.provider == "demo").also {
                            device = it
                        }
                val voices = provider.listVoices()
                val voice = voices.firstOrNull { it.id == p.voiceId } ?: error("missing_voice")
                val expression = ExpressionSettings.read(p.expression)
                val phrasePauses = listOf(Control.Before, Control.After).any {
                    expression[it] != it.initial
                }
                val chunks = narrationSegments(p.normalized, voice.caps.maxChars,
                    onlineVoice(p.provider) && !phrasePauses)
                require(chunks.isNotEmpty())
                val timeline = JSONArray()
                val duration: Long
                if (p.format == "mp3") {
                    require(
                        p.normalized.length <= voice.caps.maxChars && "mp3" in voice.caps.formats
                    ) {
                        "long_mp3"
                    }
                    provider.generateSpeech(
                        SpeechRequest(p.normalized, p.language, voice, expression, "mp3", p.id),
                        pending,
                    )
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(pending.absolutePath)
                        duration =
                            retriever
                                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                ?.toLongOrNull() ?: error("unsupported_audio")
                    } finally {
                        retriever.release()
                    }
                } else {
                    require("wav" in voice.caps.formats)
                    duration =
                        Wave(pending).use { wave ->
                            chunks.forEachIndexed { index, s ->
                                ensureActive()
                                val start = wave.millis
                                wave.silence(expression[Control.Before].toInt())
                                val runs =
                                    if (device != null && p.language == "mixed")
                                        TamilText.runs(
                                            s.text,
                                            voice.languages.first().substringBefore('-'),
                                        )
                                    else
                                        listOf(
                                            (if (p.language == "mixed")
                                                s.language.takeUnless { it == "und" } ?: "mixed"
                                            else p.language) to s.text
                                        )
                                for ((runIndex, run) in runs.withIndex()) {
                                    val lang = run.first
                                    val spoken = run.second
                                    val key =
                                        hash(
                                            JSONArray(
                                                    listOf(
                                                        "v1",
                                                        if (p.freshTake) p.id else "",
                                                        p.provider,
                                                        p.endpoint,
                                                        voice.provider,
                                                        voice.id,
                                                        lang,
                                                        spoken,
                                                        expression.json().toString(),
                                                    )
                                                )
                                                .toString()
                                        )
                                    val cached = File(segmentDir(applicationContext), key + ".wav")
                                    // Read through a private scratch copy so clearing the cache
                                    // cannot invalidate a render.
                                    val piece = File(temp, "segment.wav")
                                    val reused =
                                        runCatching { cached.copyTo(piece, true) }.isSuccess
                                    if (!reused) {
                                        provider.generateSpeech(
                                            SpeechRequest(
                                                spoken,
                                                lang,
                                                voice,
                                                expression,
                                                "wav",
                                                p.id + "-" + index + "-" + runIndex,
                                            ),
                                            piece,
                                        )
                                        wave.append(piece)
                                        val staging =
                                            File(segmentDir(applicationContext), p.id + ".tmp")
                                        piece.copyTo(staging, true)
                                        Files.move(
                                            staging.toPath(),
                                            cached.toPath(),
                                            StandardCopyOption.REPLACE_EXISTING,
                                            StandardCopyOption.ATOMIC_MOVE,
                                        )
                                    } else wave.append(piece)
                                }
                                wave.silence(expression[Control.After].toInt())
                                if (
                                    index < chunks.lastIndex &&
                                        s.paragraph != chunks[index + 1].paragraph
                                )
                                    wave.silence(expression[Control.Paragraph].toInt())
                                timeline.put(
                                    JSONObject()
                                        .put("start", start)
                                        .put("end", wave.millis)
                                        .put("p", s.paragraph)
                                        .put("text", s.text)
                                )
                                val progress = (index + 1) * 100 / chunks.size
                                if (
                                    index == chunks.lastIndex ||
                                        index == 0 ||
                                        progress != index * 100 / chunks.size
                                )
                                    dao.progress(id, progress)
                            }
                            wave.finish(expression.normalizeVolume)
                            wave.millis
                        }
                }
                ensureActive()
                Files.move(
                    pending.toPath(),
                    out.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
                withContext(NonCancellable) {
                    if (dao.ready(id, out.name, duration, timeline.toString()) == 0) out.delete()
                }
                val files =
                    segmentDir(applicationContext)
                        .listFiles { f -> f.extension == "wav" }
                        .orEmpty()
                        .sortedByDescending { it.lastModified() }
                var used = 0L
                files.forEach {
                    used += it.length()
                    if (used > 96L * 1024 * 1024) it.delete()
                }
                Result.success()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (!directVoice(p.provider) && retryable(e) && runAttemptCount < 3) Result.retry()
                else {
                    dao.finish(id, Status.Failed, issue(e))
                    Result.failure()
                }
            } finally {
                device?.close()
                pending.delete()
                temp.deleteRecursively()
                File(segmentDir(applicationContext), p.id + ".tmp").delete()
            }
        }
}
