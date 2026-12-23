package io.github.nomadcxx.readify.tts

import io.github.nomadcxx.readify.net.EndpointPolicy
import io.github.nomadcxx.readify.tts.ProviderException.Kind
import java.net.InetAddress
import java.net.UnknownHostException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OpenAiCompatProviderTest {
    @get:Rule
    val server = TestServer()

    @get:Rule
    val otherServer = TestServer()

    private val realNames = EndpointPolicy { InetAddress.getAllByName(it).toList() }

    private fun provider(
        baseUrl: String = server.url("/v1"),
        apiKey: String = "",
        policy: EndpointPolicy = realNames,
        localNetworkGranted: Boolean = false,
    ) = OpenAiCompatProvider(baseUrl, apiKey, "tts-1", "alloy", policy) { localNetworkGranted }

    private fun audio(contentType: String? = "audio/mpeg") = MockResponse.Builder()
        .body(Buffer().writeUtf8("MP3"))
        .apply { if (contentType != null) setHeader("Content-Type", contentType) }
        .build()

    @Test
    fun `asks the server for mp3 speech`() = runTest {
        server.enqueue(audio("Audio/MPEG; rate=24000"))

        val result = provider(baseUrl = server.url("/v1/"), apiKey = " abc\n").synthesize(request())

        assertArrayEquals("MP3".toByteArray(), result.audio)
        assertEquals("audio/mpeg", result.mimeType)
        assertTrue(result.marks.isEmpty())
        assertEquals("Hello world".length, result.billableChars)
        val sent = server.takeRequest()
        assertEquals("/v1/audio/speech", sent.target)
        assertEquals("Bearer abc", sent.headers["Authorization"])
        assertEquals("application/json", sent.headers["Content-Type"])
        assertEquals(
            Json.parseToJsonElement(
                """{"model":"simba-3.5","voice":"harper_32","input":"Hello world","response_format":"mp3"}""",
            ),
            Json.parseToJsonElement(sent.body!!.utf8()),
        )
    }

    @Test
    fun `a server without a key gets no authorization header`() = runTest {
        server.enqueue(audio())

        provider().synthesize(request())

        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `audio without a specific type is treated as the mp3 it asked for`() = runTest {
        for (type in listOf(null, "application/octet-stream")) {
            server.enqueue(audio(type))
            assertEquals("audio/mpeg", provider().synthesize(request()).mimeType)
        }
    }

    @Test
    fun `a success that is not audio is a bad response`() = runTest {
        val responses = listOf(
            "text/html" to "<html>Sign in</html>",
            "application/json" to """{"error":"Hello world"}""",
            "application/problem+json; charset=utf-8" to "{}",
            "text/plain" to "oops",
            "audio/mpeg" to "",
        )
        for ((type, body) in responses) {
            val before = server.requestCount
            server.enqueue(body, 200, "Content-Type" to type)

            val error = failureOf { provider().synthesize(request()) }

            assertEquals(type, Kind.BAD_RESPONSE, error.kind)
            assertFalse("Hello world" in error.message!!)
            assertEquals(type, 1, server.requestCount - before)
        }
    }

    @Test
    fun `status codes decide the error and whether to retry`() = runTest {
        val expected = listOf(
            Triple(401, Kind.AUTH, 1),
            Triple(403, Kind.AUTH, 1),
            Triple(402, Kind.QUOTA, 1),
            Triple(422, Kind.BAD_REQUEST, 1),
            Triple(429, Kind.RATE_LIMIT, 2),
            Triple(500, Kind.NETWORK, 2),
            Triple(503, Kind.NETWORK, 2),
        )
        for ((status, kind, requests) in expected) {
            val before = server.requestCount
            repeat(3) { server.enqueue("Hello world", status, "Retry-After" to "0") }

            val error = failureOf { provider().synthesize(request()) }

            assertEquals("$status", kind, error.kind)
            assertFalse("Hello world" in error.message!!)
            assertEquals("$status", requests, server.requestCount - before)
            server.drain()
        }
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
    fun `a redirect to another host is refused`() = runTest {
        val target = "Location" to "http://localhost:${otherServer.port}/v1/audio/speech"
        for (status in listOf(302, 307)) {
            otherServer.enqueue(audio())
            server.enqueue("", status, target)
            val error = failureOf { provider(apiKey = "abc").synthesize(request()) }
            assertEquals("$status", Kind.BAD_RESPONSE, error.kind)
        }
        assertEquals(2, server.requestCount)
        assertEquals(0, otherServer.requestCount)
    }

    @Test
    fun `a blocked local address is reported without connecting`() = runTest {
        var lookups = 0
        val policy = EndpointPolicy {
            lookups++
            listOf(InetAddress.getByName("192.168.1.5"))
        }

        val error = failureOf { provider("http://home.example/v1", policy = policy).synthesize(request()) }

        assertEquals(Kind.LOCAL_NETWORK_BLOCKED, error.kind)
        assertEquals("Readify isn't allowed to reach your local network.", error.message)
        // A connection would have looked the name up again.
        assertEquals(1, lookups)
    }

    @Test
    fun `insecure and invalid addresses are refused without connecting`() = runTest {
        for (url in listOf("http://203.0.113.1/v1", "http://missing.invalid/v1", "ftp://x", "")) {
            val policy = EndpointPolicy {
                if (it == "missing.invalid") throw UnknownHostException(it)
                listOf(InetAddress.getByName(it))
            }
            val error = failureOf { provider(url, policy = policy).synthesize(request()) }
            assertEquals(url, Kind.BAD_REQUEST, error.kind)
        }
    }

    /** The first lookup is the check; later ones are made when connecting. */
    private fun changingName(vararg answers: String): EndpointPolicy {
        val remaining = answers.toMutableList()
        return EndpointPolicy {
            listOf(InetAddress.getByName(if (remaining.size > 1) remaining.removeAt(0) else remaining[0]))
        }
    }

    @Test
    fun `a name that changes after the check is refused when connecting`() = runTest {
        val url = "http://changing.example:${server.port}/v1"
        server.enqueue(audio())

        val public = failureOf { provider(url, policy = changingName("127.0.0.1", "203.0.113.1")).synthesize(request()) }
        val local = failureOf { provider(url, policy = changingName("127.0.0.1", "192.168.1.5")).synthesize(request()) }

        assertEquals(Kind.BAD_REQUEST, public.kind)
        assertEquals(Kind.LOCAL_NETWORK_BLOCKED, local.kind)
        assertEquals(0, server.requestCount)
        provider(url, policy = changingName("127.0.0.1")).synthesize(request())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `an unknown local name is blocked without permission and unreachable with it`() = runTest {
        for (scheme in listOf("http", "https")) {
            var lookups = 0
            val policy = EndpointPolicy {
                lookups++
                throw UnknownHostException(it)
            }
            val url = "$scheme://server.local/v1"

            val blocked = failureOf { provider(url, policy = policy).synthesize(request()) }
            assertEquals(scheme, Kind.LOCAL_NETWORK_BLOCKED, blocked.kind)
            assertEquals(scheme, 1, lookups)

            val unreachable = failureOf {
                provider(url, policy = policy, localNetworkGranted = true).synthesize(request())
            }
            assertEquals(scheme, Kind.NETWORK, unreachable.kind)
        }
    }

    @Test
    fun `a local name that resolves only when connecting is still judged`() = runTest {
        fun resolvingLater(address: String): EndpointPolicy {
            var lookups = 0
            return EndpointPolicy {
                if (lookups++ == 0) throw UnknownHostException(it)
                listOf(InetAddress.getByName(address))
            }
        }
        val url = "http://server.local:${server.port}/v1"
        server.enqueue(audio())

        val public = failureOf {
            provider(url, policy = resolvingLater("203.0.113.1"), localNetworkGranted = true).synthesize(request())
        }
        assertEquals(Kind.BAD_REQUEST, public.kind)
        assertEquals(0, server.requestCount)

        provider(url, policy = resolvingLater("127.0.0.1"), localNetworkGranted = true).synthesize(request())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `lists voices given as names or objects`() = runTest {
        server.enqueue("""{"voices":["alloy",{"id":"v2","name":"Second"},{"name":"Only name"},{}]}""")

        assertEquals(
            listOf(
                VoiceInfo("alloy", "alloy", "en-US", listOf("tts-1")),
                VoiceInfo("v2", "Second", "en-US", listOf("tts-1")),
                VoiceInfo("Only name", "Only name", "en-US", listOf("tts-1")),
            ),
            provider().listVoices(),
        )
        assertEquals("/v1/audio/voices", server.takeRequest().target)
    }

    @Test
    fun `tries the second voice list and then the configured voice`() = runTest {
        server.enqueue("", 404)
        server.enqueue("""["nova"]""")
        assertEquals(listOf("nova"), provider().listVoices().map { it.id })
        server.takeRequest()
        assertEquals("/v1/voices", server.takeRequest().target)

        server.enqueue("<html></html>")
        server.enqueue("""{"voices":[]}""")
        assertEquals(listOf("alloy"), provider().listVoices().map { it.id })
    }

    private suspend fun assertListAndTestFail(label: String, kind: Kind, provider: () -> OpenAiCompatProvider) {
        assertEquals("$label, voices", kind, failureOf { provider().listVoices() }.kind)
        val tested = provider().testConnection().exceptionOrNull()
        assertEquals("$label, test", kind, (tested as? ProviderException)?.kind)
    }

    @Test
    fun `listing and testing report refused addresses`() = runTest {
        for (url in listOf("http://203.0.113.1/v1", "ftp://x", "")) {
            assertListAndTestFail(url, Kind.BAD_REQUEST) { provider(url) }
        }

        val url = "http://changing.example:${server.port}/v1"
        assertListAndTestFail("changes when connecting", Kind.BAD_REQUEST) {
            provider(url, policy = changingName("127.0.0.1", "203.0.113.1"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `listing and testing report a redirecting server`() = runTest {
        val target = "Location" to "http://localhost:${otherServer.port}/v1/models"
        repeat(4) { server.enqueue("", 302, target) }
        otherServer.enqueue("[]")

        assertListAndTestFail("redirect", Kind.BAD_RESPONSE) { provider() }

        assertEquals(2, server.requestCount)
        assertEquals(0, otherServer.requestCount)
    }

    @Test
    fun `only a missing list falls back to the configured voice`() = runTest {
        for (status in listOf(404, 405, 410)) {
            repeat(2) { server.enqueue("", status) }
            assertEquals("$status", listOf("alloy"), provider().listVoices().map { it.id })
        }
        server.enqueue("", 400)
        assertEquals(Kind.BAD_REQUEST, failureOf { provider().listVoices() }.kind)
    }

    @Test
    fun `a busy voice list is asked for twice at most`() = runTest {
        repeat(5) { server.enqueue("", 503, "Retry-After" to "0") }

        assertEquals(Kind.NETWORK, failureOf { provider().listVoices() }.kind)

        assertEquals(2, server.requestCount)
    }

    @Test
    fun `testing the connection succeeds when the server answers`() = runTest {
        server.enqueue("{}")
        server.enqueue("""["nova","echo"]""")
        assertEquals("Connected (2 voices).", provider().testConnection().getOrThrow())
        assertEquals("/v1/models", server.takeRequest().target)

        // Small local servers often have neither list.
        repeat(3) { server.enqueue("", 404) }
        assertEquals("Connected (1 voice).", provider().testConnection().getOrThrow())
    }

    @Test
    fun `testing the connection reports why it failed`() = runTest {
        server.enqueue("", 401)
        assertEquals(Kind.AUTH, (provider().testConnection().exceptionOrNull() as ProviderException).kind)

        val local = provider("http://192.168.1.5:8004/v1").testConnection().exceptionOrNull()
        assertEquals(Kind.LOCAL_NETWORK_BLOCKED, (local as ProviderException).kind)

        repeat(2) { server.enqueue("", 500) }
        assertEquals(Kind.NETWORK, (provider().testConnection().exceptionOrNull() as ProviderException).kind)
    }
}
