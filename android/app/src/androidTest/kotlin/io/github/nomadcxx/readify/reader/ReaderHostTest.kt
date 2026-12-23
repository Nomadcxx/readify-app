package io.github.nomadcxx.readify.reader

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nomadcxx.readify.data.HighlightSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.coroutines.resume

@RunWith(AndroidJUnit4::class)
class ReaderHostTest {
    private fun withHost(test: suspend (ReaderHost) -> Unit) = runBlocking {
        withContext(Dispatchers.Main) {
            val host = ReaderHost(InstrumentationRegistry.getInstrumentation().targetContext)
            try {
                withTimeout(20_000) {
                    assertEquals(ReaderMessage.Ready, host.messages.first())
                    test(host)
                }
            } finally {
                host.destroy()
            }
        }
    }

    private suspend fun ReaderHost.eval(script: String) =
        suspendCancellableCoroutine { next -> view.evaluateJavascript(script) { next.resume(it) } }

    @Test
    fun cutsTextIntoPassages() = withHost { host ->
        host.send(HostMessage.LoadText("d1", "", "First one.\n\nSecond one.", HighlightSettings()))
        val document = host.messages.filterIsInstance<ReaderMessage.Document>().first()
        assertEquals("d1", document.documentId)
        assertEquals(listOf("First one.", "Second one."), document.chunks.map { it.text })
    }

    @Test
    fun refusesEveryOtherAddress() = withHost { host ->
        host.eval("location.href = 'https://example.com/'")
        host.eval("window.open('https://example.com/')")
        delay(1_500)
        assertEquals("https://appassets.androidplatform.net/index.html", host.view.url)

        // Even the app itself cannot load one.
        host.view.loadUrl("https://example.com/")
        delay(1_500)
        assertTrue(host.eval("document.body.innerText").contains("ERR_HTTP_RESPONSE_CODE_FAILURE"))
    }

    @Test
    fun reportsWhenAndroidEndsThePage() = withHost { host ->
        host.view.loadUrl("chrome://crash")
        assertTrue(host.crashed.first { it })
    }
}
