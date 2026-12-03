package studio.tamil.voice

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import okhttp3.tls.*
import org.junit.*
import org.junit.Assert.*
import studio.tamil.voice.domain.*
import studio.tamil.voice.speech.*

class ProxyTest {
    lateinit var server: MockWebServer
    lateinit var provider: ProxyProvider

    @Before
    fun start() {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientTls =
            HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server =
            MockWebServer().apply {
                useHttps(serverTls.sslSocketFactory(), false)
                start()
            }
        val client =
            ProxyProvider.defaultClient()
                .newBuilder()
                .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
                .callTimeout(2, TimeUnit.SECONDS)
                .build()
        provider = ProxyProvider(server.url("/").toString(), client)
    }

    @After
    fun close() {
        server.shutdown()
    }

    @Test
    fun rejectCleartextAndCredentials() {
        assertThrows(IllegalArgumentException::class.java) {
            ProxyProvider.endpoint("http://localhost")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProxyProvider.endpoint("https://foo:bar@example.org")
        }
    }

    @Test
    fun timeoutsAreRetryable() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val error = runCatching { provider.listVoices() }.exceptionOrNull()
        assertTrue(error != null && retryable(error))
    }

    @Test
    fun rateLimitIsRetryableButDeniedIsFinal() = runBlocking {
        for (code in listOf(429, 403)) {
            server.enqueue(MockResponse().setResponseCode(code))
            val error = runCatching { provider.listVoices() }.exceptionOrNull()!!
            assertEquals(code == 429, retryable(error))
        }
    }

    @Test
    fun cancellationPropagates() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.IO) { provider.listVoices() }
        assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(3, TimeUnit.SECONDS) })
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test
    fun remoteJobDownloadsNegotiatedFormat() = runBlocking {
        server.enqueue(
            MockResponse()
                .setBody(
                    """{"voices":[{"id":"test","name":"Fixture","provider":"test","languages":["ta-IN","en-IN"],"capabilities":{"formats":["wav"],"controls":["speed"],"maxChars":900}}]}"""
                )
        )
        val voice = provider.listVoices().single()
        assertEquals(setOf(Control.Speed), voice.caps.controls)
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"id":"fixture-job"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"ready"}"""))
        server.enqueue(
            MockResponse().setHeader("Content-Type", "audio/wav").setBody("fixture bytes")
        )
        val target = File.createTempFile("proxy-test", ".wav")
        try {
            provider.generateSpeech(
                SpeechRequest("வணக்கம்", "ta", voice, ExpressionSettings(), requestId = "test-1"),
                target,
            )
            assertEquals("fixture bytes", target.readText())
            server.takeRequest()
            val post = server.takeRequest()
            assertEquals("test-1", post.getHeader("Idempotency-Key"))
            val sent = org.json.JSONObject(post.body.readUtf8())
            assertEquals("வணக்கம்", sent.getString("text"))
            assertTrue(sent.getBoolean("prepared"))
            assertFalse(sent.getJSONObject("expression").has("emotion"))
            assertEquals("/speech/fixture-job/status", server.takeRequest().path)
            assertEquals("/speech/fixture-job/download", server.takeRequest().path)
        } finally {
            target.delete()
        }
    }

    @Test
    fun replicationUsesSeparateRecordingsAndCapability() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"voiceReplicationAvailable":true}"""))
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"id":"fixture"}"""))
        assertTrue(provider.replicationAvailable())
        provider.replicate("Fixture", byteArrayOf(1, 2), byteArrayOf(3, 4))
        assertEquals("/capabilities", server.takeRequest().path)
        val upload = server.takeRequest()
        assertEquals("/replicated-voices", upload.path)
        val payload = org.json.JSONObject(upload.body.readUtf8())
        assertTrue(payload.getBoolean("consentConfirmed"))
        assertNotEquals(payload.getString("referenceWav"), payload.getString("consentWav"))
    }

    @Test
    fun cancellingAcceptedGenerationDeletesRemoteJob() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(req: RecordedRequest): MockResponse {
                    requests += req.method + " " + req.path
                    return when (req.method) {
                        "POST" -> MockResponse().setBody("""{"id":"cancel-me"}""")
                        "DELETE" -> MockResponse().setResponseCode(204)
                        else -> MockResponse().setBody("""{"status":"running"}""")
                    }
                }
            }
        val voice =
            Voice(
                "test",
                "Fixture",
                setOf("ta-IN"),
                "fixture",
                false,
                ProviderCapabilities(emptySet()),
            )
        val target = File.createTempFile("cancel-test", ".wav")
        try {
            val job =
                launch(Dispatchers.IO) {
                    provider.generateSpeech(
                        SpeechRequest(
                            "வணக்கம்",
                            "ta",
                            voice,
                            ExpressionSettings(),
                            requestId = "x",
                        ),
                        target,
                    )
                }
            withTimeout(5000) { while (requests.none { it.startsWith("GET") }) delay(25) }
            job.cancelAndJoin()
            assertTrue(requests.contains("DELETE /speech/cancel-me"))
            assertTrue(job.isCancelled)
        } finally {
            target.delete()
        }
    }
}
