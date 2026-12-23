package io.github.nomadcxx.readify.ui

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nomadcxx.readify.FakeProvider
import io.github.nomadcxx.readify.ReadifyApp
import io.github.nomadcxx.readify.SharedFiles
import io.github.nomadcxx.readify.ShowWhenLocked
import io.github.nomadcxx.readify.allowNotifications
import io.github.nomadcxx.readify.data.ReadingPosition
import io.github.nomadcxx.readify.data.Settings
import io.github.nomadcxx.readify.data.StoredDocument
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.model.SpeechChunk
import io.github.nomadcxx.readify.playback.PlaybackStatus
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
        runBlocking {
            // Each test starts with an empty list.
            app.documents.library().first().forEach { app.documents.remove(it.id) }
            app.documents.deleteRemoved()
        }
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

    private fun click(label: String) = compose.onNode(hasText(label) or hasContentDescription(label)).performClick()

    private fun goHome() {
        waitUntil("a screen") { isShown(ADD) || isShown("Back to your list") || isShown("Close page") }
        if (isShown("Close page")) click("Close page")
        waitUntil("a screen") { isShown(ADD) || isShown("Back to your list") }
        if (isShown("Back to your list")) click("Back to your list")
        waitUntil("the list") { isShown("Paste") }
    }

    private fun newText() {
        goHome()
        click(ADD)
        waitUntil("the text field") { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun listenTo(text: String) {
        newText()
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
        newText()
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
        waitUntil("the reader") { isShown("Back to your list") }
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
        waitUntil("the last document") { state.documentId != null }
        assertTrue(isShown("Shared words."))
    }

    @Test
    fun selectedTextWaitsToBeHeard() {
        send(Intent.ACTION_PROCESS_TEXT, Intent.EXTRA_PROCESS_TEXT, "Selected words.")
        waitUntil("the text") { isShown("Selected words.") }
        assertEquals("nothing is read before Listen", 0, provider.requests.get())
    }

    /** Saved without the reader, so that the list has something in it. */
    private fun save(vararg titles: String, passages: Int = 1) = runBlocking {
        for (title in titles) {
            val chunks = List(passages) { SpeechChunk(it, "blk-$it", 0, 0, 0, "$title has a few words to read.") }
            app.documents.save(StoredDocument(title, title, chunks.joinToString("\n\n") { it.text }, chunks, null))
        }
    }

    private fun library() = runBlocking { app.documents.library().first() }

    private fun queue() = library().filter { it.queuePlace != null }.sortedBy { it.queuePlace }.map { it.id }

    private fun menu(title: String, choice: String) {
        click("More for $title")
        waitUntil("the menu") { isShown(choice) }
        click(choice)
        waitUntil("the menu to go") { !isShown(choice) }
    }

    @Test
    fun removesAnItemFromItsMenuAndBringsItBack() {
        save("Owls", "Bats")
        waitUntil("the list") { isShown("Owls") && isShown("Bats") }
        menu("Owls", "Remove")
        waitUntil("it to go") { !isShown("Owls") }
        assertEquals(listOf("Bats"), library().map { it.id })
        click("Undo")
        waitUntil("it to come back") { isShown("Owls") }

        compose.onNodeWithText("Owls").performTouchInput { swipeLeft() }
        waitUntil("it to go") { !isShown("Owls") }
        click("Undo")
        waitUntil("it to come back") { isShown("Owls") }

        menu("Owls", "Remove")
        waitUntil("Undo") { isShown("Undo") }
        waitUntil("Undo to go") { !isShown("Undo") }
        waitUntil("it to be deleted") { runBlocking { app.documents.load("Owls") } == null }
    }

    @Test
    fun removingWhatIsReadStopsItAndLeavesTheReader() {
        startPlaying("Something nobody wants to hear any more of, after a few words of it have been read.")
        click("Remove")
        waitUntil("the list") { isShown("Your list is empty") }
        assertEquals(null, state.documentId)
        assertTrue(isShown("Undo"))
    }

    @Test
    fun theQueuePlaysOnAndTheReaderFollows() {
        save("Owls", "Bats")
        waitUntil("the list") { isShown("Owls") }
        menu("Bats", "Add to Up next")
        waitUntil("the queue") { isShown("Up next") }
        menu("Owls", "Play next")
        waitUntil("the order") { queue() == listOf("Owls", "Bats") }

        startPlaying("Two words.")
        waitUntil("the next") { state.documentId == "Owls" && state.status == PlaybackStatus.Playing }
        waitUntil("its text") { eval("document.body.innerText").contains("Owls has a few") }
        // Leaving one that is not wanted goes on with the queue too.
        click("Remove")
        waitUntil("the one after") { state.documentId == "Bats" && state.status == PlaybackStatus.Playing }
        waitUntil("its text") { eval("document.body.innerText").contains("Bats has a few") }
        waitUntil("the end") { library().single { it.id == "Bats" }.isFinished && state.status == PlaybackStatus.Paused }
        assertEquals(emptyList<String>(), queue())
        goHome()
        waitUntil("the list") { isShown("Finished") }
    }

    @Test
    fun theQueuePlaysOnWithTheAppOutOfSight() {
        save("Owls")
        runBlocking { app.documents.enqueue("Owls") }
        startPlaying("A few words that end soon.")
        activity.moveToState(Lifecycle.State.CREATED)
        waitUntil("the next") { state.documentId == "Owls" && state.status == PlaybackStatus.Playing }
        waitUntil("a few words") { (state.position?.charInBlock ?: 0) > 5 }
        assertTrue(!state.startRefused)
    }

    @Test
    fun anotherArticleWaitsWhileOneIsPlaying() {
        val url = "https://owls.invalid/p/later"
        answerWith(url, "<article><h1>How owls fly</h1>${"<p>${"Owls fly without any sound at all. ".repeat(8)}</p>".repeat(4)}</article>")
        startPlaying("One paragraph with a good many words in it. ".repeat(12))
        val id = state.documentId
        send(Intent.ACTION_SEND, Intent.EXTRA_TEXT, url)
        waitUntil("the choice") { isShown("Play later") }
        assertEquals(id, state.documentId)
        assertEquals(PlaybackStatus.Playing, state.status)
        click("Play later")
        waitUntil("the queue") { queue().size == 1 }

        val later = queue().single()
        click("Play now")
        waitUntil("the article") { state.documentId == later && state.status == PlaybackStatus.Playing }
        waitUntil("the queue to be empty") { queue().isEmpty() }
        assertTrue(library().single { it.id == id }.readChars > 0)
    }

    @Test
    fun goesOnFromTheListWhereItStopped() {
        save("Owls", passages = 4)
        runBlocking { app.documents.savePosition("Owls", ReadingPosition(2, "blk-2", 0)) }
        waitUntil("the list") { isShown("Play Owls") }
        click("Play Owls")
        waitUntil("playback") { state.documentId == "Owls" && state.status == PlaybackStatus.Playing }
        assertEquals(2, state.position?.chunkIndex)
        click("Pause Owls")
        waitUntil("the pause") { state.status == PlaybackStatus.Paused }
        compose.onNode(hasText("Owls") and hasClickAction() and !hasText("Pasted text")).performClick()
        waitUntil("the reader") { isShown("Back to your list") }
        assertEquals("Owls", state.documentId)
    }

    @Test
    fun anArticleThatChangedStaysOneItemAndKeepsItsPlace() {
        val url = "https://owls.invalid/p/changing"
        val text = "<p>${"Owls fly without any sound at all. ".repeat(20)}</p>"
        answerWith(url, "<article><h1>How owls fly</h1>${text.repeat(4)}</article>")
        send(Intent.ACTION_SEND, Intent.EXTRA_TEXT, url)
        waitUntil("the reader") { isShown("Play") && library().size == 1 }
        val id = library().single().id
        waitUntil("the article") { state.documentId == id }
        instrumentation.runOnMainSync { app.engine.next() }
        val place = state.position
        answerWith(url, "<article><h1>How owls fly</h1>${text.repeat(6)}</article>")
        send(Intent.ACTION_SEND, Intent.EXTRA_TEXT, url)
        waitUntil("the longer article") { library().single().totalChars > 4_000 && state.totalChars > 4_000 }
        assertEquals(id, library().single().id)
        assertEquals(place, state.position)
    }

    /** Draws a PDF, puts it where another app would have it, and shares it from there. */
    private fun sharePdf(name: String, vararg pages: (Canvas, Paint) -> Unit) {
        val pdf = PdfDocument()
        pages.forEachIndexed { i, draw ->
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(600, 800, i + 1).create())
            draw(page.canvas, Paint().apply { textSize = 11f })
            pdf.finishPage(page)
        }
        File(SharedFiles.folder(app), name).outputStream().use(pdf::writeTo)
        pdf.close()
        shareFile(name)
    }

    private fun shareFile(name: String) = activity.onActivity {
        val intent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("application/pdf")
        it.startActivity(intent.putExtra(Intent.EXTRA_STREAM, SharedFiles.address(app, name)))
    }

    /** Two columns under a header that every page has. */
    private fun columns(number: Int): (Canvas, Paint) -> Unit = { canvas, paint ->
        canvas.drawText("The Silent Wing", 50f, 40f, paint)
        canvas.drawText("$number", 540f, 40f, paint)
        for ((x, name) in listOf(50f to "left", 320f to "right")) {
            for (line in 0..7) canvas.drawText("Page $number $name line $line says a few words.", x, 100f + line * 14, paint)
        }
    }

    private fun pdfFiles() = app.pdfs.folder.list()?.toList().orEmpty()

    @Test
    fun readsASharedPdfInOrderAndMarksItsPages() {
        val before = state.documentId
        sharePdf("Owls at night.pdf", columns(1), columns(2), columns(3))
        waitUntil("the PDF") { isShown("Play") && state.documentId != before && library().size == 1 }
        assertEquals("nothing is paid for before Play", 0, provider.requests.get())
        val item = library().single()
        assertEquals("Owls at night", item.title)
        val text = runBlocking { app.documents.load(item.id)!!.chunks }.joinToString(" ") { it.text }
        assertTrue(text, text.startsWith("Page 1 left line 0") && "Silent" !in text)
        assertTrue(text, text.indexOf("Page 1 left line 7") < text.indexOf("Page 1 right line 0"))
        assertTrue(text, text.indexOf("Page 1 right line 7") < text.indexOf("Page 2 left line 0"))

        compose.onNodeWithContentDescription("Play").performClick()
        waitUntil("playback") { state.status == PlaybackStatus.Playing }
        waitUntil("the word on the page") { eval("document.querySelectorAll('.marks .word').length") != "0" }
        assertEquals("true", eval("document.querySelectorAll('canvas').length > 0"))

        // A touch on "right line 3" goes on from there.
        val (x, y) = eval(
            "(() => { const b = document.querySelector('section').getBoundingClientRect(), s = b.width / 600; " +
                "return [(b.left + 330 * s) * devicePixelRatio, (b.top + 138 * s) * devicePixelRatio]; })()",
        ).trim('[', ']').split(',').map { it.toFloat() }
        touch(x to y)
        waitUntil("the touched line") {
            val place = state.position ?: return@waitUntil false
            val block = runBlocking { app.documents.load(item.id)!!.chunks }.filter { it.blockId == place.blockId }
            val chunk = block.last { it.blockCharOffset <= place.charInBlock }
            chunk.text.drop(place.charInBlock - chunk.blockCharOffset).startsWith("Page 1 right line 3")
        }
    }

    @Test
    fun theSamePdfStaysOneItemAndIsDeletedWithIt() {
        sharePdf("Owls.pdf", columns(1), columns(2))
        waitUntil("the PDF") { library().size == 1 && state.documentId == library().single().id }
        val id = library().single().id
        instrumentation.runOnMainSync { app.engine.next() }
        val place = state.position
        goHome()
        assertTrue(isShown("PDF"))

        shareFile("Owls.pdf")
        waitUntil("the reader") { isShown("Back to your list") && isShown("Play") }
        assertEquals(listOf(id), library().map { it.id })
        assertEquals(place, state.position)

        click("Remove")
        waitUntil("the empty list") { library().isEmpty() }
        assertEquals(listOf("$id.pdf"), pdfFiles())
        // Shared once more while it could still be undone.
        shareFile("Owls.pdf")
        waitUntil("the reader") { library().size == 1 && isShown("Back to your list") }
        click("Remove")
        waitUntil("the notice") { isShown("Undo") }
        waitUntil("the notice to go") { !isShown("Undo") }
        waitUntil("the file to go") { pdfFiles().isEmpty() }
    }

    @Test
    fun saysWhyAPdfCannotBeRead() {
        sharePdf("Scan.pdf", { canvas, paint -> canvas.drawRect(50f, 50f, 300f, 300f, paint) })
        waitUntil("the reason") { isShown("This PDF can't be opened") }
        assertTrue(compose.onAllNodes(hasText("OCR", substring = true)).fetchSemanticsNodes().isNotEmpty())
        click("OK")
        waitUntil("the file to go") { pdfFiles().isEmpty() }

        File(SharedFiles.folder(app), "page.pdf").writeText("<html>Please sign in</html>")
        shareFile("page.pdf")
        waitUntil("the reason") { isShown("This file isn't a PDF.") }
        click("OK")

        File(SharedFiles.folder(app), "broken.pdf").writeText("%PDF-1.7 and then nothing of use")
        shareFile("broken.pdf")
        waitUntil("the reason") { isShown("This PDF is damaged.") }
        click("OK")
        waitUntil("the file to go") { pdfFiles().isEmpty() }
        assertTrue(library().isEmpty())
    }

    @Test
    fun countsPagesWithoutTextAndLeavesPlaybackAlone() {
        startPlaying(List(20) { "Something that goes on for quite a while." }.joinToString(" "))
        val id = state.documentId
        sharePdf("Part scan.pdf", columns(1), { canvas, paint -> canvas.drawRect(50f, 50f, 300f, 300f, paint) })
        waitUntil("the choice") { isShown("Play later") }
        waitUntil("the count") { isShown("1 page has no text to read") }
        assertEquals(id, state.documentId)
        assertEquals(PlaybackStatus.Playing, state.status)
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

    private companion object {
        const val ADD = "Add a link or text"
    }
}
