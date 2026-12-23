package io.github.nomadcxx.readify.tts

import java.util.concurrent.TimeUnit
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertThrows
import org.junit.rules.ExternalResource

/** Starts a fresh server on the loopback address for each test. */
class TestServer : ExternalResource() {
    private val server = MockWebServer()

    val port get() = server.port
    val requestCount get() = server.requestCount

    override fun before() = server.start()

    override fun after() = server.close()

    fun url(path: String = "") = "http://127.0.0.1:$port$path"

    fun enqueue(body: String, code: Int = 200, vararg headers: Pair<String, String>) {
        val response = MockResponse.Builder().code(code).body(body)
        for ((name, value) in headers) response.setHeader(name, value)
        server.enqueue(response.build())
    }

    fun enqueue(response: MockResponse) = server.enqueue(response)

    /** Drops responses that were queued but not asked for. */
    fun drain() {
        server.dispatcher = QueueDispatcher()
    }

    fun takeRequest(): RecordedRequest =
        checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "No request arrived" }
}

fun request(text: String = "Hello world", language: String? = null) =
    SynthesisRequest(text = text, voiceId = "harper_32", model = "simba-3.5", language = language)

suspend fun failureOf(block: suspend () -> Unit): ProviderException {
    val result = runCatching { block() }
    return assertThrows(ProviderException::class.java) { result.getOrThrow() }
}
