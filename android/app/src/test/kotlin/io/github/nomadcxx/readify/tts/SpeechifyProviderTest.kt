package io.github.nomadcxx.readify.tts

import io.github.nomadcxx.readify.model.WordMark
import io.github.nomadcxx.readify.tts.ProviderException.Kind
import java.util.Base64
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SpeechifyProviderTest {
    @get:Rule
    val server = TestServer()

    private fun provider(key: String = "sk_test_123") = SpeechifyProvider(key, server.url())

    private fun speech(marks: String = "[]", format: String = "mp3", billed: String = "11") =
        """{"audio_data":"${Base64.getEncoder().encodeToString("FAKE_MP3_BYTES".toByteArray())}",
            "audio_format":"$format","billable_characters_count":$billed,"speech_marks":$marks}"""

    @Test
    fun `pages through voices and puts personal voices before staff picks`() = runTest {
        server.enqueue(
            """{"voices":[
                {"id":"zoe","type":"shared","display_name":"Zoe","locale":"en-GB"},
                {"id":"adam","type":"shared","display_name":"adam"},
                {"id":"second","type":"shared","display_name":"Second","staff_pick_rank":2},
                {"id":"harper_32","type":"shared","display_name":"Harper","locale":"en-US","gender":"female",
                 "staff_pick_rank":1,"models":[{"name":"simba-3.5"},{"name":"simba-3.2"}]}
               ],"has_more":true,"next_cursor":"page 2&x"}""",
        )
        server.enqueue(
            """{"voices":[
                {"id":"harper_32","type":"shared","display_name":"Repeated"},
                {"id":"my-clone","type":"personal","display_name":"My Cloned Voice","locale":"en-US",
                 "models":[{"name":"simba-3.5"}]}
               ],"has_more":false,"next_cursor":null}""",
        )

        val voices = provider().listVoices()

        assertEquals(listOf("my-clone", "harper_32", "second", "adam", "zoe"), voices.map { it.id })
        assertEquals(VoiceInfo("harper_32", "Harper", "en-US", listOf("simba-3.5", "simba-3.2")), voices[1])
        assertEquals(VoiceInfo("adam", "adam", "en-US", listOf("simba-3.5")), voices[3])
        val first = server.takeRequest()
        assertEquals("/v1/voices", first.target)
        assertEquals("Bearer sk_test_123", first.headers["Authorization"])
        assertEquals("page 2&x", server.takeRequest().url.queryParameter("cursor"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `synthesizes with the chosen language`() = runTest {
        server.enqueue(
            speech(
                """{"type":"sentence","chunks":[
                    {"type":"word","start":0,"end":5,"start_time":0,"end_time":300,"value":"Hello"},
                    {"type":"word","start":6,"end":11,"start_time":300,"end_time":700.4,"value":"world"}]}""",
            ),
        )

        val result = provider().synthesize(request(language = " en-US "))

        assertArrayEquals("FAKE_MP3_BYTES".toByteArray(), result.audio)
        assertEquals("audio/mpeg", result.mimeType)
        assertEquals(11, result.billableChars)
        assertEquals(listOf(WordMark(0, 5, 0, 300, "Hello"), WordMark(6, 11, 300, 700, "world")), result.marks)
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/v1/audio/speech", sent.target)
        assertEquals("Bearer sk_test_123", sent.headers["Authorization"])
        assertEquals("application/json", sent.headers["Content-Type"])
        assertEquals("application/json", sent.headers["Accept"])
        assertEquals(
            Json.parseToJsonElement(
                """{"input":"Hello world","voice_id":"harper_32","model":"simba-3.5","audio_format":"mp3",
                    "options":{"text_normalization":true,"loudness_normalization":true},"language":"en-US"}""",
            ),
            Json.parseToJsonElement(sent.body!!.utf8()),
        )
    }

    @Test
    fun `leaves out an unset language and passes on normalization choices`() = runTest {
        server.enqueue(speech())

        provider().synthesize(request().copy(textNormalization = false, loudnessNormalization = false))

        assertEquals(
            Json.parseToJsonElement(
                """{"input":"Hello world","voice_id":"harper_32","model":"simba-3.5","audio_format":"mp3",
                    "options":{"text_normalization":false,"loudness_normalization":false}}""",
            ),
            Json.parseToJsonElement(server.takeRequest().body!!.utf8()),
        )
    }

    @Test
    fun `flattens nested marks in time order and skips incomplete ones`() = runTest {
        server.enqueue(
            speech(
                """{"type":"document","chunks":[
                    {"type":"sentence","start":7,"end":13,"start_time":450,"end_time":900,"value":"World!",
                     "nested_chunks":[{"type":"word","start":7,"end":13,"start_time":450,"end_time":900,"value":"World!"}]},
                    {"type":"sentence","start":0,"end":6,"start_time":0,"end_time":400,"value":"Hello.",
                     "chunks":[{"type":"word","start":0,"end":6,"start_time":0,"end_time":400,"value":"Hello."}]},
                    {"type":"word","start":14,"value":"no times"}]}""",
            ),
        )

        assertEquals(
            listOf(WordMark(0, 6, 0, 400, "Hello."), WordMark(7, 13, 450, 900, "World!")),
            provider().synthesize(request()).marks,
        )
    }

    @Test
    fun `reports the returned format and falls back to the text length for billing`() = runTest {
        server.enqueue(speech(marks = "null", format = "ogg", billed = "null"))
        server.enqueue(speech(format = "wav"))

        val ogg = provider().synthesize(request())
        assertEquals("audio/ogg", ogg.mimeType)
        assertEquals("Hello world".length, ogg.billableChars)
        assertEquals("audio/wav", provider().synthesize(request()).mimeType)
    }

    @Test
    fun `key, credit and request errors are not retried`() = runTest {
        val kinds = mapOf(
            401 to Kind.AUTH, 403 to Kind.AUTH, 402 to Kind.QUOTA, 400 to Kind.BAD_REQUEST, 404 to Kind.BAD_REQUEST,
        )
        for ((status, kind) in kinds) {
            val before = server.requestCount
            server.enqueue("echo: Secret passage sk_test_123", status)

            val error = failureOf { provider().synthesize(request("Secret passage")) }

            assertEquals("$status", kind, error.kind)
            assertEquals("$status", 1, server.requestCount - before)
            assertFalse(error.message!!, "Secret" in error.message!! || "sk_test" in error.message!!)
        }
    }

    @Test
    fun `rate limits and server errors are retried once`() = runTest {
        for ((status, kind) in mapOf(429 to Kind.RATE_LIMIT, 500 to Kind.NETWORK, 503 to Kind.NETWORK)) {
            val before = server.requestCount
            // OkHttp resends by itself after a 503 like this unless told not to.
            repeat(3) { server.enqueue("busy", status, "Retry-After" to "0") }

            assertEquals(kind, failureOf { provider().synthesize(request()) }.kind)

            assertEquals("$status", 2, server.requestCount - before)
            server.drain()
        }
    }

    @Test
    fun `a busy voice list is asked for twice at most`() = runTest {
        repeat(5) { server.enqueue("", 503, "Retry-After" to "0") }

        assertEquals(Kind.NETWORK, failureOf { provider().listVoices() }.kind)

        assertEquals(2, server.requestCount)
    }

    /** OkHttp has its own handling for these, which can resend or fail in other ways. */
    @Test
    fun `other statuses OkHttp acts on are reported after one request`() = runTest {
        for (status in listOf(407, 408, 421)) {
            for (attempt in listOf<suspend () -> Unit>({ provider().listVoices() }, { provider().synthesize(request()) })) {
                val before = server.requestCount
                repeat(3) { server.enqueue("", status) }

                assertEquals("$status", Kind.BAD_REQUEST, failureOf(attempt).kind)

                assertEquals("$status", 1, server.requestCount - before)
                server.drain()
            }
        }
    }

    @Test
    fun `a retry can succeed`() = runTest {
        server.enqueue("busy", 429)
        server.enqueue(speech())

        assertEquals(11, provider().synthesize(request()).billableChars)
    }

    @Test
    fun `a dropped connection is retried once`() = runTest {
        repeat(3) {
            server.enqueue(MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).build())
        }

        assertEquals(Kind.NETWORK, failureOf { provider().synthesize(request()) }.kind)

        assertEquals(2, server.requestCount)
    }

    @Test
    fun `cancelling stops the request without a retry`() = runTest {
        server.enqueue(MockResponse.Builder().body(speech()).onResponseBody(SocketEffect.Stall).build())
        server.enqueue(speech())
        var outcome: Throwable? = null

        val job = launch { outcome = runCatching { provider().synthesize(request()) }.exceptionOrNull() }
        testScheduler.runCurrent()
        withContext(Dispatchers.IO) { server.takeRequest() }
        job.cancelAndJoin()

        assertTrue("$outcome", outcome is CancellationException)
        withContext(Dispatchers.IO) {
            withTimeout(5.seconds) { while (providerHttpClient.dispatcher.runningCallsCount() > 0) delay(10) }
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `trims the key`() = runTest {
        server.enqueue(speech())

        provider(" abc\n").synthesize(request())

        assertEquals("Bearer abc", server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `a missing or malformed key sends nothing`() = runTest {
        for (key in listOf("", " \n", "abc\ndef", "kéy")) {
            val error = failureOf { provider(key).synthesize(request()) }
            assertEquals(Kind.AUTH, error.kind)
            assertTrue(error.message!!, "Settings" in error.message!!)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `an unusable success response is reported and not billed again`() = runTest {
        val bodies = listOf("", "<html></html>", "[]", "{}", """{"audio_data":""}""", """{"audio_data":"%%%"}""")
        for (body in bodies) {
            val before = server.requestCount
            server.enqueue(body)
            assertEquals(body, Kind.BAD_RESPONSE, failureOf { provider().synthesize(request()) }.kind)
            assertEquals(body, 1, server.requestCount - before)
        }
    }

    @Test
    fun `redirects are refused`() = runTest {
        server.enqueue("", 302, "Location" to server.url("/elsewhere"))

        assertEquals(Kind.BAD_RESPONSE, failureOf { provider().synthesize(request()) }.kind)

        assertEquals(1, server.requestCount)
    }

    @Test
    fun `testing the connection reads one page and reports failures`() = runTest {
        server.enqueue("""{"voices":[{"id":"a"},{"id":"b"}],"has_more":true,"next_cursor":"x"}""")
        server.enqueue("", 401)

        assertEquals("Connected to Speechify AI (2+ voices available).", provider().testConnection().getOrThrow())
        val failure = provider().testConnection().exceptionOrNull()
        assertEquals(Kind.AUTH, (failure as ProviderException).kind)
        assertNull(provider("").testConnection().getOrNull())
        assertEquals(2, server.requestCount)
    }
}
