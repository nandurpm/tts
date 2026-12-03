package studio.tamil.voice

import org.junit.Assert.*
import org.junit.Test
import studio.tamil.voice.domain.*

class LanguageTest {
    @Test
    fun spacesParagraphsCuesAndTamilMarks() {
        assertEquals(
            "வணக்கம் உலகம்!\n\nHello",
            TamilText.normalize(
                "<curious> வணக்கம்   உலகம்! 🙂\n\n\n[excited] Hello",
                "mixed",
                Preparation(),
                emptyList(),
            ),
        )
    }

    @Test
    fun detectionAndRunOrder() {
        assertEquals("mixed", TamilText.language("இது LED 12.5%"))
        assertEquals("und", TamilText.language("15%"))
        assertEquals("en", TamilText.language("coil"))
        assertEquals(
            listOf("ta", "en", "ta"),
            TamilText.runs("ஒரு relay இங்கே.", "ta").map { it.first },
        )
    }

    @Test
    fun datesCurrencyPhoneAndTamilDigits() {
        assertEquals(
            "twenty nine february two thousand twenty four",
            Numbers.expand("2024-02-29", false),
        )
        assertEquals("31/02/2025", Numbers.expand("31/02/2025", false))
        assertEquals("இருபத்து ஐந்து சதவீதம்", Numbers.expand("௨௫%", true))
        assertEquals("one hundred five rupees", Numbers.expand("₹105", false))
        assertEquals(
            "zero one two three four five six seven eight nine",
            Numbers.expand("0123456789", false),
        )
    }

    @Test
    fun rulesDoNotCascadeAndPreservedTermsSurvive() {
        val rules =
            listOf(
                PronunciationRule("LED", "", true),
                PronunciationRule("சென்னை", "சென்னையை"),
                PronunciationRule("X", "LED"),
                PronunciationRule("2026", "", true),
            )
        assertEquals(
            "சென்னையை LED LED 2026 XL",
            TamilText.normalize(
                "சென்னை LED X 2026 XL",
                "mixed",
                Preparation(numbers = true, technical = true),
                rules,
            ),
        )
    }

    @Test
    fun orderedBoundedChunks() {
        val s = "அ".repeat(140) + "\nSecond paragraph. Third sentence!"
        val parts = TamilText.segments(s, 40)
        assertTrue(parts.all { it.text.length <= 40 })
        assertEquals(
            "அ".repeat(140),
            parts.filter { it.paragraph == 0 }.joinToString("") { it.text },
        )
        assertEquals(1, parts.last().paragraph)
    }

    @Test
    fun boundedControlsAndModes() {
        assertEquals(2f, Control.Speed.bound(9f))
        assertEquals(0f, Control.Pitch.bound(Float.NaN))
        assertEquals(Mode.Offline, effectiveMode(Mode.Auto, false))
        assertEquals(Mode.Online, effectiveMode(Mode.Auto, true))
        assertEquals(Mode.Offline, effectiveMode(Mode.Offline, true))
        assertEquals(Mode.Online, effectiveMode(Mode.Online, false))
    }

    @Test
    fun catalogFiltersUnknownQualityLast() {
        fun voice(id: String, lang: String, q: Int?) =
            Voice(id, id, setOf(lang), "test", true, ProviderCapabilities(emptySet()), quality = q)
        val a = voice("a", "ta-IN", null)
        val b = voice("b", "ta-IN", 400)
        val c = voice("c", "en-IN", 500)
        assertEquals(
            listOf(b, a),
            visibleVoices(listOf(a, b, c), "", "ta", null, "quality", emptyList()),
        )
        assertEquals(
            listOf(a),
            visibleVoices(listOf(a, b), "", "all", setOf("a"), "name", emptyList()),
        )
    }
}
