package studio.tamil.voice.domain

import java.io.File
import org.json.JSONObject

enum class Mode {
    Offline,
    Online,
    Auto,
}

fun effectiveMode(mode: Mode, connected: Boolean) =
    if (mode == Mode.Auto) (if (connected) Mode.Online else Mode.Offline) else mode

enum class Control(val wire: String, val low: Float, val high: Float, val initial: Float) {
    Speed("speed", 0.5f, 2f, 1f),
    Pitch("pitch", -12f, 12f, 0f),
    Intensity("intensity", 0f, 100f, 50f),
    Expressiveness("expressiveness", 0f, 100f, 50f),
    Stability("stability", 0f, 100f, 50f),
    Similarity("similarity", 0f, 100f, 50f),
    Naturalness("naturalness", 0f, 100f, 50f),
    Emphasis("emphasis", 0f, 100f, 50f),
    Breathiness("breathiness", 0f, 100f, 0f),
    Clarity("clarity", 0f, 100f, 50f),
    Variation("variation", 0f, 100f, 50f),
    Before("pauseBeforeMs", 0f, 3000f, 0f),
    After("pauseAfterMs", 0f, 3000f, 100f),
    Paragraph("paragraphPauseMs", 0f, 5000f, 300f);

    fun bound(v: Float) = if (v.isFinite()) v.coerceIn(low, high) else initial
}

data class ExpressionSettings(
    val emotion: String = "Neutral",
    val style: String = "Conversational",
    val values: Map<Control, Float> = emptyMap(),
    val normalizeVolume: Boolean = false,
) {
    operator fun get(c: Control) = c.bound(values[c] ?: c.initial)

    fun json() =
        JSONObject().apply {
            put("emotion", emotion)
            put("style", style)
            put("normalizeVolume", normalizeVolume)
            Control.entries.forEach { put(it.wire, get(it).toDouble()) }
        }

    companion object {
        fun read(s: String): ExpressionSettings {
            val j = runCatching { JSONObject(s) }.getOrElse { JSONObject() }
            return ExpressionSettings(
                j.optString("emotion", "Neutral"),
                j.optString("style", "Conversational"),
                Control.entries.associateWith {
                    it.bound(j.optDouble(it.wire, it.initial.toDouble()).toFloat())
                },
                j.optBoolean("normalizeVolume"),
            )
        }
    }
}

data class ProviderCapabilities(
    val controls: Set<Control>,
    val emotions: List<String> = emptyList(),
    val styles: List<String> = emptyList(),
    val formats: Set<String> = setOf("wav"),
    val maxChars: Int = 1800,
)

data class Voice(
    val id: String,
    val name: String,
    val languages: Set<String>,
    val provider: String,
    val offline: Boolean,
    val caps: ProviderCapabilities,
    val description: String = "",
    val accent: String = "",
    val ageStyle: String = "",
    val limitation: String = "",
    val quality: Int? = null,
    val tamilQuality: String = "",
    val styles: List<String> = emptyList(),
)

fun visibleVoices(
    voices: List<Voice>,
    query: String,
    language: String,
    favorites: Set<String>?,
    sort: String,
    recent: List<String>,
): List<Voice> {
    val filtered =
        voices.filter {
            (query.isBlank() ||
                (it.name + " " + it.accent + " " + it.provider).contains(query, true)) &&
                (language == "all" ||
                    it.languages.any { l -> l.substringBefore('-') == language }) &&
                (favorites == null || it.id in favorites)
        }
    return when (sort) {
        "quality" -> filtered.sortedByDescending { it.quality ?: -1 }
        "recent" ->
            filtered.sortedBy { recent.indexOf(it.id).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
        "language" -> filtered.sortedBy { it.languages.sorted().firstOrNull() }
        "style" -> filtered.sortedBy { it.styles.firstOrNull() ?: "￿" }
        else -> filtered.sortedBy { it.name.lowercase() }
    }
}

data class SpeechRequest(
    val text: String,
    val language: String,
    val voice: Voice,
    val expression: ExpressionSettings,
    val format: String = "wav",
    val requestId: String,
)

data class SpeechResponse(val file: File, val format: String)

interface SpeechProvider {
    suspend fun listVoices(): List<Voice>

    fun getProviderCapabilities(voice: Voice) = voice.caps

    suspend fun isAvailable() = listVoices().isNotEmpty()

    fun supportsOfflineMode(): Boolean

    suspend fun generateSpeech(request: SpeechRequest, destination: File): SpeechResponse
}
