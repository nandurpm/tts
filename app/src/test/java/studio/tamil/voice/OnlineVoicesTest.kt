package studio.tamil.voice

import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import studio.tamil.voice.audio.Wave
import studio.tamil.voice.audio.writePcmWave
import studio.tamil.voice.domain.ExpressionSettings
import studio.tamil.voice.domain.SpeechRequest
import studio.tamil.voice.domain.narrationSegments
import studio.tamil.voice.speech.ElevenVoices
import studio.tamil.voice.speech.GeminiVoices
import studio.tamil.voice.speech.issue
import studio.tamil.voice.speech.ProxyProvider

class OnlineVoicesTest {
    @Test
    fun elevenUploadsSampleListsCloneAndProducesValidWave() = runBlocking {
        MockWebServer().use { server ->
            val provider = ElevenVoices("test-eleven-key", ProxyProvider.defaultClient(), server.url("/"))
            server.enqueue(MockResponse().setBody("""{"voice_id":"tamil_clone","requires_verification":false}"""))
            server.enqueue(MockResponse().setBody(
                """{"voices":[{"voice_id":"tamil_clone","name":"Tamil Clone","category":"cloned"}],"has_more":true,"next_page_token":"page 2"}"""
            ))
            server.enqueue(MockResponse().setBody("""{"voices":[],"has_more":false}"""))
            server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(48_000))))
            assertEquals("tamil_clone", provider.clone("Tamil Clone", byteArrayOf(2, 3, 4), "wav", false))
            val clone = server.takeRequest()
            assertEquals("/v1/voices/add", clone.path)
            assertTrue(clone.body.readUtf8().contains("filename=\"sample.wav\""))
            val voice = provider.listVoices().single()
            assertEquals("tamil_clone", voice.id)
            assertEquals("/v2/voices?page_size=100", server.takeRequest().path)
            assertTrue(server.takeRequest().path!!.contains("next_page_token=page%202"))
            val wav = File.createTempFile("eleven-fixture", ".wav")
            val joined = File.createTempFile("eleven-joined", ".wav")
            try {
                provider.generateSpeech(SpeechRequest("வணக்கம்", "ta", voice,
                    ExpressionSettings(), requestId = "test"), wav)
                val request = server.takeRequest()
                assertEquals("test-eleven-key", request.getHeader("xi-api-key"))
                assertEquals("/v1/text-to-speech/tamil_clone?output_format=pcm_24000", request.path)
                val json = JSONObject(request.body.readUtf8())
                assertEquals("eleven_v3", json.getString("model_id"))
                assertEquals("ta", json.getString("language_code"))
                Wave(joined).use {
                    it.append(wav)
                    it.finish(false)
                    assertEquals(1000L, it.millis)
                }
            } finally {
                wav.delete()
                joined.delete()
            }
        }
    }

    @Test
    fun geminiDirectSendsKeyInHeaderAndPreservesWav() = runBlocking {
        MockWebServer().use { server ->
            val provider = GeminiVoices("test-google-key", ProxyProvider.defaultClient(), server.url("/"))
            val wave = File.createTempFile("gemini-fixture", ".wav")
            try {
                writePcmWave(wave, ByteArray(48_000))
                val expected = wave.readBytes()
                val encoded = Base64.getEncoder().encodeToString(expected)
                server.enqueue(MockResponse().setBody(
                    """{"steps":[{"type":"model_output","content":[{"type":"audio","data":"$encoded"}]}]}"""
                ))
                val text = "வணக்கம். This is Tamil speech."
                provider.generateSpeech(SpeechRequest(text, "mixed", provider.listVoices().first(),
                    ExpressionSettings(style = "Documentary"), requestId = "test"), wave)
                val request = server.takeRequest()
                assertEquals("/v1beta/interactions", request.path)
                assertEquals("test-google-key", request.getHeader("x-goog-api-key"))
                val payload = JSONObject(request.body.readUtf8())
                val content = payload.getJSONArray("input").getJSONObject(0)
                    .getJSONArray("content").getJSONObject(0)
                assertEquals("gemini-3.8-flash-tts", payload.getString("model"))
                assertEquals(1, payload.getJSONObject("response_format").length())
                assertEquals("audio", payload.getJSONObject("response_format").getString("type"))
                assertEquals(text, content.getString("text"))
                assertTrue(content.getJSONArray("annotations").getJSONObject(0)
                    .getString("style").contains("Documentary"))
                assertArrayEquals(expected, wave.readBytes())
            } finally {
                wave.delete()
            }
        }
    }

    @Test
    fun geminiRejectedInteractionFallsBackToTheSameVoiceAndPlaysPcm() = runBlocking {
        MockWebServer().use { server ->
            val provider = GeminiVoices("test-google-key", ProxyProvider.defaultClient(), server.url("/"))
            val wav = File.createTempFile("gemini-fallback", ".wav")
            val joined = File.createTempFile("gemini-joined", ".wav")
            try {
                server.enqueue(MockResponse().setResponseCode(400).setBody(
                    """{"error":{"status":"INVALID_ARGUMENT"}}"""
                ))
                val pcm = Base64.getEncoder().encodeToString(ByteArray(48_000))
                server.enqueue(MockResponse().setBody(
                    """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16; rate=24000","data":"$pcm"}}]}}]}"""
                ))
                val voice = provider.listVoices().first()
                val script = "வணக்கம். This is Tamil speech."
                provider.generateSpeech(SpeechRequest(script, "mixed", voice,
                    ExpressionSettings(), requestId = "test"), wav)
                assertEquals("/v1beta/interactions", server.takeRequest().path)
                val fallback = server.takeRequest()
                assertEquals("/v1beta/models/gemini-3.8-flash-tts:generateContent", fallback.path)
                assertEquals("test-google-key", fallback.getHeader("x-goog-api-key"))
                val body = JSONObject(fallback.body.readUtf8())
                val config = body.getJSONObject("generationConfig")
                assertEquals("AUDIO", config.getJSONArray("responseModalities").getString(0))
                assertEquals(voice.id, config.getJSONObject("speechConfig")
                    .getJSONObject("voiceConfig").getString("voice"))
                assertEquals(script, body.getJSONArray("contents").getJSONObject(0)
                    .getJSONArray("parts").getJSONObject(0).getString("text"))
                Wave(joined).use {
                    it.append(wav)
                    assertEquals(1000L, it.millis)
                }
            } finally {
                wav.delete()
                joined.delete()
            }
        }
    }

    @Test
    fun geminiInvalidKeyDoesNotTriggerAnotherRequest() = runBlocking {
        MockWebServer().use { server ->
            val provider = GeminiVoices("test-google-key", ProxyProvider.defaultClient(), server.url("/"))
            val wav = File.createTempFile("gemini-key", ".wav")
            try {
                server.enqueue(MockResponse().setResponseCode(400).setBody(
                    """{"error":{"status":"INVALID_ARGUMENT","details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"API_KEY_INVALID"}]}}"""
                ))
                val voice = provider.listVoices().first()
                val error = runCatching {
                    provider.generateSpeech(SpeechRequest("வணக்கம்", "ta", voice,
                        ExpressionSettings(), requestId = "test"), wav)
                }.exceptionOrNull()!!
                assertEquals("provider_key_invalid", issue(error))
                assertEquals(1, server.requestCount)
            } finally {
                wav.delete()
            }
        }
    }

    @Test
    fun elevenSpeechOnlyKeyCanUseManualVoiceAndExplicitModelFallback() = runBlocking {
        MockWebServer().use { server ->
            val provider = ElevenVoices("test-key", ProxyProvider.defaultClient(), server.url("/"), "manualVoice")
            server.enqueue(MockResponse().setResponseCode(401).setBody(
                """{"detail":{"status":"missing_permissions","message":"Sensitive provider message"}}"""
            ))
            val voice = provider.listVoices().single()
            assertEquals("manualVoice", voice.id)
            server.enqueue(MockResponse().setResponseCode(403).setBody(
                """{"error":{"code":"model_access_denied"}}"""
            ))
            server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(48_000))))
            val file = File.createTempFile("eleven-model", ".wav")
            try {
                provider.generateSpeech(SpeechRequest("தமிழ்", "ta", voice, ExpressionSettings(), requestId = "test"), file)
                assertEquals("/v2/voices?page_size=100", server.takeRequest().path)
                assertEquals("eleven_v3", JSONObject(server.takeRequest().body.readUtf8()).getString("model_id"))
                val retry = JSONObject(server.takeRequest().body.readUtf8())
                assertEquals("eleven_flash_v2_5", retry.getString("model_id"))
                assertEquals("ta", retry.getString("language_code"))
                assertEquals(48_044L, file.length())
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun elevenUsesCorrectWaveRateWhenProviderRejects24kPcm() = runBlocking {
        MockWebServer().use { server ->
            val provider = ElevenVoices("test-key", ProxyProvider.defaultClient(), server.url("/"), "manualVoice")
            server.enqueue(MockResponse().setBody("""{"voices":[]}"""))
            server.enqueue(MockResponse().setResponseCode(422).setBody(
                """{"error":{"code":"output_format_not_supported"}}"""
            ))
            server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(32_000))))
            val file = File.createTempFile("eleven-format", ".wav")
            val joined = File.createTempFile("eleven-format-resample", ".wav")
            try {
                val voice = provider.listVoices().single()
                provider.generateSpeech(SpeechRequest("தமிழ்", "ta", voice, ExpressionSettings(), requestId = "test"), file)
                server.takeRequest()
                assertTrue(server.takeRequest().path!!.endsWith("output_format=pcm_24000"))
                assertTrue(server.takeRequest().path!!.endsWith("output_format=pcm_16000"))
                Wave(joined).use {
                    it.append(file)
                    assertEquals(1000L, it.millis)
                }
            } finally {
                file.delete()
                joined.delete()
            }
        }
    }

    @Test
    fun elevenReportsExhaustedCreditsWithoutRetrying() = runBlocking {
        MockWebServer().use { server ->
            val provider = ElevenVoices("test-key", ProxyProvider.defaultClient(), server.url("/"), "manualVoice")
            server.enqueue(MockResponse().setBody("""{"voices":[]}"""))
            server.enqueue(MockResponse().setResponseCode(401).setBody(
                """{"detail":{"status":"quota_exceeded","message":"Sensitive provider message"}}"""
            ))
            val file = File.createTempFile("eleven-quota", ".wav")
            try {
                val voice = provider.listVoices().single()
                val request = SpeechRequest("Test", "en", voice, ExpressionSettings(), requestId = "test")
                val failure = runCatching { provider.generateSpeech(request, file) }.exceptionOrNull()!!
                assertEquals("provider_billing", issue(failure))
                assertFalse(failure.toString().contains("Sensitive"))
                assertEquals(2, server.requestCount)
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun narrationCombinesSentencesWithoutCrossingParagraphs() {
        val script = "First sentence. Second sentence.\nAnother paragraph."
        val passages = narrationSegments(script, 100, true)
        assertEquals(listOf("First sentence. Second sentence.", "Another paragraph."),
            passages.map { it.text })
        assertEquals(3, narrationSegments(script, 100, false).size)
        assertTrue(narrationSegments(script, 32, true).all { it.text.length <= 32 })
    }
}
