package studio.tamil.voice.domain

import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale

data class PronunciationRule(
    val original: String,
    val spoken: String,
    val preserve: Boolean = false,
)

data class Segment(val text: String, val paragraph: Int, val language: String)

data class Preparation(
    val numbers: Boolean = false,
    val abbreviations: Boolean = false,
    val technical: Boolean = false,
    val punctuation: Boolean = true,
    val enabled: Boolean = true,
)

object TamilText {
    const val MAX_SCRIPT = 80000
    private val cues =
        Regex(
            """(?i)(?:<(?:curious|excited|explaining|amazed|calm|happy|sad|serious|warm|thoughtful|pause|neutral|friendly|inspirational|storytelling|documentary|teacher)>|\[(?:curious|excited|explaining|amazed|calm|happy|sad|serious|warm|thoughtful|pause|neutral|friendly|inspirational|storytelling|documentary|teacher)])"""
        )
    private val words = Regex("""[\p{L}\p{M}\p{N}]+""")

    fun wordCount(s: String) = words.findAll(s).count()

    fun language(s: String): String {
        val tamil = s.any { it in '\u0b80'..'\u0bff' && it.isLetter() }
        val english = s.any { it in 'A'..'Z' || it in 'a'..'z' }
        return when {
            tamil && english -> "mixed"
            tamil -> "ta"
            english -> "en"
            else -> "und"
        }
    }

    private val abbreviations =
        mapOf("Dr." to "Doctor", "Prof." to "Professor", "திரு." to "திரு", "திருமதி." to "திருமதி")
    private val technical =
        mapOf(
            "relay" to "ரிலே",
            "coil" to "காயில்",
            "voltage" to "வோல்டேஜ்",
            "sensor" to "சென்சார்",
            "LED" to "எல் ஈ டி",
        )

    fun normalize(
        raw: String,
        mode: String,
        options: Preparation,
        rules: List<PronunciationRule>,
    ): String {
        require(raw.length <= MAX_SCRIPT)
        var input =
            Normalizer.normalize(raw, Normalizer.Form.NFC).replace("\r\n", "\n").replace('\r', '\n')
        input = cues.replace(input, "").replace(Regex("""[\p{So}\uFE0F]"""), "")
        val tamilNumbers = mode == "ta" || (mode != "en" && language(input) in setOf("ta", "mixed"))
        val dictionary = linkedMapOf<String, String>()
        if (options.enabled && options.abbreviations) dictionary.putAll(abbreviations)
        if (options.enabled && options.technical) dictionary.putAll(technical)
        for (rule in rules) if (rule.original.isNotBlank())
            dictionary[rule.original] = if (rule.preserve) rule.original else rule.spoken
        fun convert(s: String): String {
            var t = s
            if (options.enabled && options.numbers) t = Numbers.expand(t, tamilNumbers)
            if (options.enabled && options.punctuation)
                t = t.replace("…", "...").replace('，', ',').replace('！', '!').replace('？', '?')
            return t
        }
        if (dictionary.isEmpty()) input = convert(input)
        else {
            val literals =
                dictionary.keys
                    .sortedByDescending { it.length }
                    .joinToString("|") { Regex.escape(it) }
            val pattern = Regex("(?<![\\p{L}\\p{M}\\p{N}])($literals)(?![\\p{L}\\p{M}\\p{N}])")
            input = buildString {
                var cursor = 0
                for (match in pattern.findAll(input)) {
                    append(convert(input.substring(cursor, match.range.first)))
                    append(dictionary.getValue(match.value))
                    cursor = match.range.last + 1
                }
                append(convert(input.substring(cursor)))
            }
        }
        if (!options.enabled) return input.trim()
        return input
            .lines()
            .joinToString("\n") { it.replace(Regex("""[\p{Zs}\t]+"""), " ").trim() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    fun segments(text: String, limit: Int): List<Segment> {
        require(limit >= 32)
        return buildList {
            text.lines().forEachIndexed { index, line ->
                val boundary =
                    java.text.BreakIterator.getSentenceInstance(
                        Locale.forLanguageTag(if (language(line) == "en") "en-IN" else "ta-IN")
                    )
                boundary.setText(line)
                var start = boundary.first()
                var end = boundary.next()
                while (end != java.text.BreakIterator.DONE) {
                    var cursor = start
                    while (cursor < end) {
                        var stop = minOf(end, cursor + limit)
                        if (stop < end) {
                            val space = line.lastIndexOf(' ', stop)
                            if (space > cursor) stop = space
                            else {
                                val chars = java.text.BreakIterator.getCharacterInstance()
                                chars.setText(line)
                                if (!chars.isBoundary(stop))
                                    stop = chars.preceding(stop).takeIf { it > cursor } ?: stop
                            }
                        }
                        val chunk = line.substring(cursor, stop).trim()
                        if (chunk.isNotEmpty()) add(Segment(chunk, index, language(chunk)))
                        cursor = stop
                    }
                    start = end
                    end = boundary.next()
                }
            }
        }
    }

    /** Groups script runs for engines that expose separate monolingual voices. */
    fun runs(s: String, fallback: String): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        var current = ""
        val part = StringBuilder()
        for (c in s) {
            val next =
                when {
                    c in '\u0b80'..'\u0bff' && c.isLetter() -> "ta"
                    c in 'a'..'z' || c in 'A'..'Z' -> "en"
                    else -> ""
                }
            if (next.isNotEmpty() && current.isNotEmpty() && next != current) {
                if (part.isNotBlank()) result += current to part.toString().trim()
                part.clear()
            }
            if (next.isNotEmpty()) current = next
            part.append(c)
        }
        if (part.isNotBlank()) result += current.ifEmpty { fallback } to part.toString().trim()
        return result
    }
}

object Numbers {
    private val ta =
        "பூஜ்ஜியம் ஒன்று இரண்டு மூன்று நான்கு ஐந்து ஆறு ஏழு எட்டு ஒன்பது பத்து பதினொன்று பன்னிரண்டு பதின்மூன்று பதினான்கு பதினைந்து பதினாறு பதினேழு பதினெட்டு பத்தொன்பது"
            .split(" ")
    private val en =
        "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen"
            .split(" ")
    private val tensTa =
        "x x இருபது முப்பது நாற்பது ஐம்பது அறுபது எழுபது எண்பது தொண்ணூறு".split(" ")
    private val joinTa =
        "x x இருபத்து முப்பத்து நாற்பத்து ஐம்பத்து அறுபத்து எழுபத்து எண்பத்து தொண்ணூற்று".split(" ")
    private val hundreds =
        "x நூறு இருநூறு முந்நூறு நானூறு ஐந்நூறு அறுநூறு எழுநூறு எண்ணூறு தொள்ளாயிரம்".split(" ")
    private val tensEn = "x x twenty thirty forty fifty sixty seventy eighty ninety".split(" ")

    private fun spell(n: Long, t: Boolean): String {
        val ones = if (t) ta else en
        if (n < 20) return ones[n.toInt()]
        val q = (n / 10).toInt()
        val r = (n % 10).toInt()
        if (n < 100)
            return (if (t && r != 0) joinTa[q] else if (t) tensTa[q] else tensEn[q]) +
                if (r == 0) "" else " " + ones[r]
        if (n < 1000 && t) {
            val head = hundreds[(n / 100).toInt()]
            return if (n % 100 == 0L) head
            else
                (if (head.endsWith("று")) head.dropLast(1) + "்று" else "தொள்ளாயிரத்து") +
                    " " +
                    spell(n % 100, t)
        }
        val (scale, a, b) =
            when {
                n >= 10000000 -> Triple(10000000L, "கோடி", "crore")
                n >= 100000 ->
                    Triple(100000L, if (n % 100000 == 0L) "லட்சம்" else "லட்சத்து", "lakh")
                n >= 1000 -> Triple(1000L, if (n % 1000 == 0L) "ஆயிரம்" else "ஆயிரத்து", "thousand")
                else -> Triple(100L, "", "hundred")
            }
        val head =
            if (t && scale == 1000L && n / scale == 1L) a
            else spell(n / scale, t) + " " + if (t) a else b
        return head + if (n % scale == 0L) "" else " " + spell(n % scale, t)
    }

    private val monthsTa =
        "ஜனவரி பிப்ரவரி மார்ச் ஏப்ரல் மே ஜூன் ஜூலை ஆகஸ்ட் செப்டம்பர் அக்டோபர் நவம்பர் டிசம்பர்"
            .split(" ")
    private val token =
        Regex(
            """(?<![\p{L}\p{M}\d])(?:\d{4}-\d{2}-\d{2}|\d{1,2}/\d{1,2}/\d{4}|₹?\d+(?:,\d{2,3})*(?:\.\d+)?%?)(?![\p{L}\p{M}\d])"""
        )

    fun expand(s: String, t: Boolean): String {
        val digits = s.map { if (it in '௦'..'௯') '0' + (it - '௦') else it }.joinToString("")
        return token.replace(digits) { m ->
            val v = m.value
            if ('/' in v || '-' in v) {
                val date =
                    runCatching {
                            if ('-' in v) LocalDate.parse(v)
                            else
                                v.split('/').let {
                                    LocalDate.of(it[2].toInt(), it[1].toInt(), it[0].toInt())
                                }
                        }
                        .getOrNull() ?: return@replace v
                val month =
                    if (t) monthsTa[date.monthValue - 1] else date.month.name.lowercase(Locale.ROOT)
                return@replace spell(date.dayOfMonth.toLong(), t) +
                    " " +
                    month +
                    " " +
                    spell(date.year.toLong(), t)
            }
            val clean = v.trimStart('₹').trimEnd('%').replace(",", "")
            val main = clean.substringBefore('.')
            fun digitsOf(d: String) = d.map { (if (t) ta else en)[it - '0'] }.joinToString(" ")
            val integer =
                if (main.length >= 10 || main.length > 1 && main[0] == '0') digitsOf(main)
                else spell(main.toLong(), t)
            integer +
                (if ('.' in clean)
                    (if (t) " புள்ளி " else " point ") + digitsOf(clean.substringAfter('.'))
                else "") +
                (if (v.startsWith('₹')) if (t) " ரூபாய்" else " rupees" else "") +
                (if (v.endsWith('%')) if (t) " சதவீதம்" else " percent" else "")
        }
    }
}

/** Give neural narration enough context for prosody while retaining paragraph breaks. */
internal fun narrationSegments(text: String, limit: Int, joinSentences: Boolean): List<Segment> {
    val sentences = TamilText.segments(text, limit)
    if (!joinSentences) return sentences
    val passages = mutableListOf<Segment>()
    for (sentence in sentences) {
        val previous = passages.lastOrNull()
        if (previous != null && previous.paragraph == sentence.paragraph &&
            previous.text.length + 1 + sentence.text.length <= limit) {
            val passage = previous.text + " " + sentence.text
            passages[passages.lastIndex] = previous.copy(text = passage, language = TamilText.language(passage))
        } else {
            passages += sentence
        }
    }
    return passages
}
