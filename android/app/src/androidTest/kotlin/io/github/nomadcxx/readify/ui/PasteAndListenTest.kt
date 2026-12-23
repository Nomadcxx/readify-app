package io.github.nomadcxx.readify.ui

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nomadcxx.readify.FakeProvider
import io.github.nomadcxx.readify.ReadifyApp
import io.github.nomadcxx.readify.ShowWhenLocked
import io.github.nomadcxx.readify.allowNotifications
import io.github.nomadcxx.readify.data.Settings
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.playback.PlaybackStatus
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The whole app with the real page, player and service. Only the provider is fake. */
@RunWith(AndroidJUnit4::class)
class PasteAndListenTest {
    @get:Rule(order = 0)
    val showWhenLocked = ShowWhenLocked()

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ReadifyApp
    private val provider = FakeProvider(wordMs = 600)
    private lateinit var activity: ActivityScenario<MainActivity>

    private val state get() = app.engine.state.value

    @Before
    fun open() {
        allowNotifications()
        app.testProvider = provider
        app.testPage = { pages[it] }
        app.settings.update { Settings(activeProvider = ProviderId.SPEECHIFY) }
        activity = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun close() {
        instrumentation.runOnMainSync { app.engine.stop() }
        activity.close()
        app.testProvider = null
        app.testPage = null
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000
        compose.waitForIdle()
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for $what; $state" }
            Thread.sleep(50)
            // The test rule draws only when asked to, and its clock stands still in between.
            compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
        }
    }

    private fun isShown(text: String) = compose.onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()

    private fun listenTo(text: String) {
        // The app opens the last document, if an earlier test left one.
        waitUntil("a screen") { isShown("New text") || isShown("Listen") }
        Thread.sleep(500)
        if (isShown("New text")) compose.onNodeWithContentDescription("New text").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement(text)
        compose.onNodeWithText("Listen").performClick()
    }

    private fun startPlaying(text: String) {
        val before = state.documentId
        listenTo(text)
        waitUntil("playback") { state.documentId != before && state.status == PlaybackStatus.Playing }
    }

    private fun webView(): WebView {
        fun find(view: View): WebView? = view as? WebView
            ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
        lateinit var found: WebView
        waitUntil("the reader") {
            var web: WebView? = null
            activity.onActivity { web = find(it.window.decorView) }
            web?.let { found = it } != null
        }
        return found
    }

    private fun eval(script: String, web: WebView = webView()): String {
        val answer = CompletableFuture<String>()
        instrumentation.runOnMainSync { web.evaluateJavascript(script) { answer.complete(it) } }
        return answer.get(10, TimeUnit.SECONDS)
    }

    /** The highlighted sentence and word, or "[]" without any. */
    private fun highlight() =
        eval("[...CSS.highlights.values()].flatMap((h) => [...h]).map((r) => [r.startOffset, r.endOffset, `${'$'}{r}`])")

    private fun touch(vararg points: Pair<Float, Float>) {
        val web = webView()
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, point: Pair<Float, Float>) {
            instrumentation.runOnMainSync {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, point.first, point.second, 0)
                web.dispatchTouchEvent(event)
                event.recycle()
            }
            Thread.sleep(20)
        }
        send(MotionEvent.ACTION_DOWN, points.first())
        points.drop(1).forEach { send(MotionEvent.ACTION_MOVE, it) }
        send(MotionEvent.ACTION_UP, points.last())
    }

    private fun tapParagraph(index: Int) {
        val (x, y) = eval(
            """(() => {
                const text = document.querySelectorAll('p')[$index].firstChild, r = document.createRange();
                r.setStart(text, 0); r.setEnd(text, 1);
                const b = r.getBoundingClientRect();
                return [(b.left + b.right) / 2 * devicePixelRatio, (b.top + b.bottom) / 2 * devicePixelRatio];
            })()""",
        ).trim('[', ']').split(',').map { it.toFloat() }
        touch(x to y)
    }

    @Test
    fun readsPastedTextWithAMovingHighlight() {
        startPlaying("The first paragraph has quite a few words in it to read.\n\nThe second paragraph is here.")
        waitUntil("a highlight") { highlight() != "[]" }
        val first = highlight()
        waitUntil("the highlight to move") { highlight() != first }

        tapParagraph(1)
        waitUntil("the second paragraph") { state.position?.blockId == "blk-1" }
        waitUntil("playback") { state.status == PlaybackStatus.Playing }
    }

    @Test
    fun scrollingAwayOffersToFollowAgain() {
        startPlaying(List(40) { "Paragraph number $it has quite a few words in it to read aloud." }.joinToString("\n\n"))
        waitUntil("a highlight") { highlight() != "[]" }
        touch(*Array(12) { 400f to 1000f - it * 70f })
        waitUntil("Follow Reading") { isShown("Follow Reading") }
        assertNotEquals("0", eval("Math.round(scrollY)"))
        compose.onNodeWithText("Follow Reading").performClick()
        waitUntil("the button to go") { !isShown("Follow Reading") }
        waitUntil("the current place") { eval("Math.round(scrollY)").toInt() < 60 }
    }

    @Test
    fun rotationKeepsThePlaceWithoutPayingAgain() {
        startPlaying("One paragraph with a good many words in it, so that it is still being read after turning.")
        waitUntil("a few words") { (state.position?.charInBlock ?: 0) > 10 }
        val id = state.documentId
        val requests = provider.requests.get()
        val before = state.position!!.charInBlock

        activity.recreate()

        waitUntil("a highlight") { highlight() != "[]" }
        assertEquals(id, state.documentId)
        assertEquals(PlaybackStatus.Playing, state.status)
        assertTrue(state.position!!.charInBlock >= before)
        assertEquals(requests, provider.requests.get())
    }

    @Test
    fun sendsNothingToAHiddenReader() {
        startPlaying("One paragraph with a good many words in it, so that it is still being read once hidden from view.")
        waitUntil("a highlight") { highlight() != "[]" }
        val web = webView()
        eval("{ const go = readifyHost.onmessage; window.seen = 0; readifyHost.onmessage = (e) => { seen++; go(e); }; }", web)
        waitUntil("messages") { eval("seen", web).toInt() > 0 }

        activity.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(300)
        val whenHidden = eval("seen", web)
        val position = state.position
        Thread.sleep(1_500)
        assertNotEquals(position, state.position)
        assertEquals(whenHidden, eval("seen", web))

        instrumentation.runOnMainSync { app.engine.pause() }
        activity.moveToState(Lifecycle.State.RESUMED)
        waitUntil("the current place") { eval("seen", web).toInt() > whenHidden.toInt() }
    }

    @Test
    fun rebuildsTheReaderAfterACrashWithoutStopping() {
        startPlaying("One paragraph with a good many words in it, so that it is still being read after the crash.")
        waitUntil("a highlight") { highlight() != "[]" }
        val old = webView()
        val requests = provider.requests.get()

        instrumentation.runOnMainSync { old.loadUrl("chrome://crash") }

        waitUntil("another reader") { webView() !== old }
        waitUntil("a highlight") { highlight() != "[]" }
        assertEquals(PlaybackStatus.Playing, state.status)
        assertEquals(requests, provider.requests.get())
    }

    @Test
    fun choosingAVoiceReadsThePassageAgainInIt() {
        startPlaying("One paragraph with a good many words in it, so that it is still being read after the change.")
        val requests = provider.requests.get()
        compose.onNodeWithText("Harper").performClick()
        waitUntil("the voices") { isShown("Oliver") }
        compose.onNodeWithText("Oliver").performClick()
        waitUntil("another request") { provider.requests.get() == requests + 1 }
        waitUntil("playback") { state.status == PlaybackStatus.Playing }
        assertEquals("oliver_32", app.settings.settings.value.voice(ProviderId.SPEECHIFY).voiceId)
        assertEquals("en-GB", app.settings.settings.value.voice(ProviderId.SPEECHIFY).language)
    }

    private fun openLink(url: String) {
        waitUntil("a screen") { isShown("New text") || isShown("Listen") }
        Thread.sleep(500)
        if (isShown("New text")) compose.onNodeWithContentDescription("New text").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement(url)
        compose.onNodeWithText("Open page").performClick()
    }

    private val pages = mutableMapOf<String, String>()

    /** What the site at [url] answers. */
    private fun answerWith(url: String, body: String) {
        pages[url] = "<html lang='en'><body>$body</body></html>"
    }

    private val article = "<article><h1>How owls fly</h1><p>${"Owls fly without any sound at all. ".repeat(8)}</p></article>"

    @Test
    fun readsTheArticleBehindALink() {
        val url = "https://owls.invalid/p/flight"
        answerWith(url, article)
        openLink(url)
        waitUntil("the article") { isShown("How owls fly") }
        assertEquals("nothing is paid for before Listen", 0, provider.requests.get())
        assertEquals("\"undefined\"", eval("typeof readifyHost"))

        val before = state.documentId
        compose.onNodeWithText("Listen").performClick()
        waitUntil("playback") { state.documentId != before && state.status == PlaybackStatus.Playing }
        waitUntil("a highlight") { highlight() != "[]" }
        assertEquals("\"How owls fly\"", eval("document.querySelector('h1').textContent"))

        // The same article again goes on from where it was.
        val id = state.documentId
        compose.onNodeWithContentDescription("Open web page").performClick()
        waitUntil("the article") { isShown("Listen") }
        compose.onNodeWithText("Listen").performClick()
        waitUntil("the reader") { isShown("New text") }
        assertEquals(id, state.documentId)
    }

    @Test
    fun saysWhenOnlyAPreviewIsFree() {
        val url = "https://owls.invalid/p/paid"
        answerWith(url, "$article<div data-testid='paywall'><a href='https://substack.com/sign-in'>Sign in</a></div>")
        openLink(url)
        waitUntil("the reason") { isShown("Only a preview is free") }
        assertTrue(isShown("Sign in"))
        assertTrue(isShown("Hear preview"))
        assertTrue(!isShown("Listen"))
    }

    @Test
    fun aPageWithoutAnArticleLeavesPlaybackAlone() {
        startPlaying("One paragraph with a good many words in it, so that it is still being read during all of this.")
        val id = state.documentId
        answerWith("https://owls.invalid/empty", "<nav><a href='/'>Home</a></nav>")
        openLink("https://owls.invalid/empty")
        waitUntil("the reason") { isShown("No article here") }
        assertTrue(!isShown("Listen"))
        assertEquals(id, state.documentId)
        assertEquals(PlaybackStatus.Playing, state.status)
    }

    private fun send(action: String, extra: String, text: String) = activity.onActivity {
        it.startActivity(Intent(it, MainActivity::class.java).setAction(action).setType("text/plain").putExtra(extra, text))
    }

    @Test
    fun aSharedArticleOpensInTheReaderReadyToPlay() {
        val url = "https://owls.invalid/p/long"
        answerWith(url, "<article><h1>How owls fly</h1>${"<p>${"Owls fly without any sound at all. ".repeat(8)}</p>".repeat(4)}</article>")
        val before = state.documentId
        send(Intent.ACTION_SEND, Intent.EXTRA_TEXT, "How owls fly $url")
        waitUntil("the cover") { isShown("Getting the article") }
        waitUntil("the reader") { isShown("Play") && state.documentId != before }
        assertEquals("nothing is paid for before Play", 0, provider.requests.get())
        compose.onNodeWithContentDescription("Play").performClick()
        waitUntil("playback") { state.status == PlaybackStatus.Playing }
    }

    @Test
    fun aSharedPageIsShownWhenOnlyAPreviewIsFree() {
        val url = "https://owls.invalid/p/paid"
        answerWith(url, "$article$article$article<div data-testid='paywall'><a href='https://substack.com/sign-in'>Sign in</a></div>")
        send(Intent.ACTION_SEND, Intent.EXTRA_TEXT, url)
        waitUntil("the reason") { isShown("Only a preview is free") }
        assertEquals(0, provider.requests.get())
    }

    @Test
    fun saysWhenASharedPageCannotBeOpened() {
        send(Intent.ACTION_SEND, Intent.EXTRA_TEXT, "https://owls.invalid/gone")
        waitUntil("the failure") { isShown("This page couldn't be opened") }
        assertTrue(isShown("No page to read"))
    }

    @Test
    fun startingWithSharedTextShowsItInsteadOfTheLastDocument() {
        startPlaying("Something read before.")
        activity.close()
        val intent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "Shared words.")
        activity = ActivityScenario.launch(intent)
        waitUntil("the last document") { isShown("Continue listening") }
        assertTrue(isShown("Shared words."))
    }

    @Test
    fun selectedTextWaitsToBeHeard() {
        send(Intent.ACTION_PROCESS_TEXT, Intent.EXTRA_PROCESS_TEXT, "Selected words.")
        waitUntil("the text") { isShown("Selected words.") }
        assertEquals("nothing is read before Listen", 0, provider.requests.get())
    }

    @Test
    fun warnsBeforeSpendingOnALongText() {
        listenTo("A sentence of a very long text. ".repeat(1_700))
        waitUntil("the warning") { isShown("This is a long text") }
        assertEquals(0, provider.requests.get())
        compose.onNodeWithText("Cancel").performClick()
        Thread.sleep(500)
        assertEquals(0, provider.requests.get())

        compose.onNodeWithContentDescription("Play").performClick()
        waitUntil("the warning") { isShown("This is a long text") }
        compose.onNodeWithText("Listen anyway").performClick()
        waitUntil("playback") { state.status == PlaybackStatus.Playing }
        assertTrue(provider.requests.get() in 1..3)
    }
}
