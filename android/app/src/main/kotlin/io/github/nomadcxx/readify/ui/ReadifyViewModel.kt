package io.github.nomadcxx.readify.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.nomadcxx.readify.ReadifyApp
import io.github.nomadcxx.readify.data.LibraryItem
import io.github.nomadcxx.readify.data.NotAPdfException
import io.github.nomadcxx.readify.data.PdfTooLargeException
import io.github.nomadcxx.readify.data.ReadingPosition
import io.github.nomadcxx.readify.data.Settings
import io.github.nomadcxx.readify.data.StoredDocument
import io.github.nomadcxx.readify.data.VoiceSettings
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.net.EndpointVerdict
import io.github.nomadcxx.readify.net.isLocalNetworkGranted
import io.github.nomadcxx.readify.playback.COST_WARNING_CHARS
import io.github.nomadcxx.readify.playback.PlaybackState
import io.github.nomadcxx.readify.playback.PlaybackStatus
import io.github.nomadcxx.readify.reader.Article
import io.github.nomadcxx.readify.reader.HostMessage
import io.github.nomadcxx.readify.reader.ReaderHost
import io.github.nomadcxx.readify.reader.ReaderMessage
import io.github.nomadcxx.readify.tts.ProviderException.Kind
import io.github.nomadcxx.readify.tts.VoiceInfo
import io.github.nomadcxx.readify.web.PageCapture
import io.github.nomadcxx.readify.web.downloadPdf
import io.github.nomadcxx.readify.web.pageAddress
import io.github.nomadcxx.readify.web.pageLink
import io.github.nomadcxx.readify.web.sharedPageLink
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** [STARTING] shows nothing, for the moment it takes to find what was read last. */
enum class Screen { STARTING, HOME, PASTE, READER, BROWSER, SETTINGS }

/** What the reader page shows. [isNew] until the page has cut it into passages and it is saved. */
data class OpenText(
    val id: String,
    val title: String,
    val text: String,
    val isNew: Boolean,
    /** Set for an article from the web, whose [text] is an [Article] as JSON. */
    val url: String? = null,
    val andPlay: Boolean = true,
    /** Then [text] is empty and the page is given the file. */
    val isPdf: Boolean = false,
)

/** [removedId] can still be brought back. */
class Notice(val text: String, val removedId: String? = null)

data class UiState(
    val screen: Screen = Screen.STARTING,
    val open: OpenText? = null,
    val following: Boolean = true,
    /** The web page being shown, and where closing it leads. */
    val pageUrl: String = "",
    val pageRequest: Int = 0,
    /** The page was shared to be heard, so it stays covered unless the user has to do something on it. */
    val isPageCovered: Boolean = false,
    val beforePage: Screen = Screen.HOME,
    val beforeSettings: Screen = Screen.HOME,
    /** [open] is only being looked at, while something else plays. */
    val isBeside: Boolean = false,
    val notice: Notice? = null,
    /** Shown on the paste screen. */
    val pasteProblem: String? = null,
    /** Why a PDF could not be opened. */
    val pdfProblem: String? = null,
    /** Asks before spending on a long document. */
    val costWarningChars: Int? = null,
)

/** What the user typed in settings, before saving. An empty [key] keeps the saved one. */
data class SettingsForm(
    val provider: ProviderId,
    val key: String,
    val address: String,
    val voice: VoiceSettings,
    val model: String,
)

data class SettingsResult(val message: String, val needsLocalPermission: Boolean = false, val saved: Boolean = false)

const val LOCAL_NETWORK_REFUSED = "Readify isn't allowed to reach your local network"

class ReadifyViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ReadifyApp
    private val engine = app.engine
    private val mutableUi = MutableStateFlow(UiState())
    private var costAcceptedFor: String? = null

    private val mutableDraft = MutableStateFlow("")

    /** Kept here because saved instance state cannot hold a long text. */
    val draft: StateFlow<String> = mutableDraft.asStateFlow()
    val ui: StateFlow<UiState> = mutableUi.asStateFlow()
    val playback: StateFlow<PlaybackState> = engine.state
    val settings: StateFlow<Settings> = app.settings.settings

    /** Null until it has been read. */
    val library: StateFlow<List<LibraryItem>?> = app.documents.library().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Tidies up, which must not meet a PDF that is only just coming in. */
    private val starting = viewModelScope.launch {
        try {
            app.documents.deleteRemoved()
            openLast()
        } finally {
            mutableUi.update { if (it.screen == Screen.STARTING) it.copy(screen = Screen.HOME) else it }
        }
    }

    init {
        viewModelScope.launch { followQueue() }
    }

    private suspend fun openLast() {
        engine.setSpeed(settings.value.speed)
        // Playback goes on without a screen, so there may be something to come back to.
        val current = engine.state.value.documentId?.let { app.documents.load(it) }
        if (current != null) {
            mutableUi.update {
                if (it.screen == Screen.STARTING) it.copy(screen = Screen.READER, open = current.toOpenText()) else it
            }
            return
        }
        val latest = app.documents.latest() ?: return
        engine.setVoice(app.voice())
        // Something shared may already have been opened.
        if (ui.value.open == null && playback.value.documentId == null) engine.open(latest.id)
    }

    /** Shows the next text when the reader's own has ended and the queue goes on. */
    private suspend fun followQueue() {
        var heard = playback.value.documentId
        playback.map { it.documentId }.distinctUntilChanged().collect { id ->
            if (id == null) return@collect
            val before = heard
            heard = id
            if (before == null || before == id || ui.value.open?.id != before) return@collect
            val next = app.documents.load(id)?.toOpenText() ?: return@collect
            mutableUi.update { if (it.open?.id == before) it.copy(open = next, isBeside = false, following = true) else it }
        }
    }

    fun show(screen: Screen) = mutableUi.update {
        val isFromMain = it.screen in setOf(Screen.HOME, Screen.PASTE, Screen.READER)
        val before = if (screen == Screen.SETTINGS && isFromMain) it.screen else it.beforeSettings
        it.copy(screen = screen, beforeSettings = before, pasteProblem = null)
    }

    /** Does not interrupt anything else that is playing. */
    fun openItem(id: String) {
        viewModelScope.launch { app.documents.load(id)?.let { present(it, andPlay = false) } }
    }

    private suspend fun present(document: StoredDocument, andPlay: Boolean, screen: Screen = Screen.READER) {
        val isBeside = !andPlay && playback.value.wantsSound && playback.value.documentId != document.id
        if (!isBeside) {
            engine.setVoice(app.voice())
            engine.open(document.id)
        }
        mutableUi.update { it.copy(screen = screen, open = document.toOpenText(), isBeside = isBeside, following = true) }
        if (andPlay) play()
    }

    /** Plays or pauses it without leaving the screen. */
    fun playItem(id: String) {
        if (playback.value.documentId == id) return if (playback.value.wantsSound) pause() else play()
        viewModelScope.launch {
            engine.setVoice(app.voice())
            engine.open(id)
            if (playback.value.documentId == id) play()
        }
    }

    fun enqueue(id: String, first: Boolean = false) {
        viewModelScope.launch {
            app.documents.enqueue(id, first)
            notify(Notice(if (first) "Plays next" else "Added to Up next"))
        }
    }

    fun dequeue(id: String) {
        viewModelScope.launch { app.documents.dequeue(id) }
    }

    /** If it is playing, the queue goes on. */
    fun remove(id: String, title: String) {
        viewModelScope.launch {
            app.documents.remove(id)
            val goesOn = playback.value.documentId == id && engine.skipToNext()
            if (playback.value.documentId == id) engine.stop()
            if (!goesOn) {
                mutableUi.update {
                    if (it.open?.id != id) it
                    else it.copy(screen = if (it.screen == Screen.READER) Screen.HOME else it.screen, open = null, isBeside = false)
                }
            }
            notify(Notice("Removed “${title.take(NOTICE_TITLE_CHARS).trim()}${if (title.length > NOTICE_TITLE_CHARS) "…" else ""}”", id))
        }
    }

    private suspend fun notify(notice: Notice) {
        val before = ui.value.notice
        mutableUi.update { it.copy(notice = notice) }
        // Its Undo is gone from the screen. Another Remove of the same item starts afresh.
        before?.removedId?.takeIf { it != notice.removedId }?.let { app.documents.deleteRemoved(it) }
    }

    fun close(notice: Notice, isUndone: Boolean) {
        mutableUi.update { if (it.notice === notice) it.copy(notice = null) else it }
        val id = notice.removedId ?: return
        viewModelScope.launch { if (isUndone) app.documents.restore(id) else app.documents.deleteRemoved(id) }
    }

    fun setDraft(text: String) {
        mutableDraft.value = text
        mutableUi.update { it.copy(pasteProblem = null) }
    }

    fun listen(text: String) {
        pageLink(text)?.let { return openPage(it) }
        val title = text.trim().lineSequence().first().take(TITLE_CHARS)
        mutableUi.update {
            it.copy(
                screen = Screen.READER,
                open = OpenText(UUID.randomUUID().toString(), title, text, isNew = true),
                pasteProblem = null,
                isBeside = false,
            )
        }
    }

    fun openPage(url: String, isCovered: Boolean = false) = mutableUi.update {
        it.copy(
            screen = Screen.BROWSER,
            pageUrl = url,
            pageRequest = it.pageRequest + 1,
            isPageCovered = isCovered,
            beforePage = when (it.screen) {
                Screen.BROWSER -> it.beforePage
                Screen.STARTING -> Screen.HOME
                else -> it.screen
            },
            pasteProblem = null,
        )
    }

    /** Remembered so that turning the phone does not go back to the first page. */
    fun visited(url: String) = mutableUi.update { it.copy(pageUrl = url) }

    fun uncoverPage() = mutableUi.update { it.copy(isPageCovered = false) }

    /** Another app sent this. Nothing is read, or paid for, before the user presses Listen or Play. */
    fun share(text: String) {
        val link = sharedPageLink(text)
        if (link != null) return openPage(link, isCovered = true)
        show(Screen.PASTE)
        if (text.isBlank()) mutableUi.update { it.copy(pasteProblem = NOTHING_TO_READ) } else setDraft(text)
    }

    /** Another app sent this file, or the user picked it. */
    fun openPdf(file: Uri) {
        val content = app.contentResolver
        // Anything else could point into Readify's own files.
        if (file.scheme != "content") return
        addPdf(url = null) { add ->
            val name = content.query(file, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            val input = content.openInputStream(file) ?: throw IOException("No file")
            input.use(add) to name.orEmpty()
        }
    }

    /** The web page being shown turned out to be a PDF. */
    fun downloadPdf(url: String, userAgent: String) =
        addPdf(url) { add -> downloadPdf(url, userAgent, add) to Uri.parse(url).lastPathSegment.orEmpty() }

    /** [copy] passes the file on and returns its new ID with the file's name. */
    private fun addPdf(url: String?, copy: ((InputStream) -> String) -> Pair<String, String>) {
        mutableUi.update { it.copy(screen = Screen.READER, open = null, isBeside = false, following = true, pdfProblem = null) }
        fun isWaitedFor() = ui.value.screen == Screen.READER && ui.value.open == null
        viewModelScope.launch {
            starting.join()
            val (id, name) = try {
                withContext(Dispatchers.IO) { copy(app.pdfs::add) }
            } catch (e: Exception) {
                // Another app's file can fail in any way, such as by taking back its permission.
                if (e is CancellationException) throw e
                if (isWaitedFor()) refusePdf(
                    when (e) {
                        is NotAPdfException -> "This file isn't a PDF."
                        is PdfTooLargeException -> "This PDF is over 200 MB, which is too large for Readify."
                        else -> if (url == null) "Readify couldn't get the file." else "Readify couldn't download it. Check your connection."
                    },
                )
                return@launch
            }
            // Opened again while its removal could still be undone.
            ui.value.notice?.takeIf { it.removedId == id }?.let { notice ->
                mutableUi.update { it.copy(notice = null) }
                app.documents.restore(notice.removedId!!)
            }
            val known = app.documents.load(id)
            when {
                // The user has gone on to something else.
                !isWaitedFor() -> if (known == null) withContext(Dispatchers.IO) { app.pdfs.delete(id) }
                known != null -> present(known, andPlay = false)
                else -> {
                    val title = name.replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "").ifBlank { "PDF" }
                    val open = OpenText(id, title, text = "", isNew = true, url, andPlay = false, isPdf = true)
                    mutableUi.update { it.copy(open = open) }
                }
            }
        }
    }

    private fun refusePdf(problem: String) =
        mutableUi.update { it.copy(screen = Screen.HOME, open = null, isBeside = false, pdfProblem = problem) }

    fun closePdfProblem() = mutableUi.update { it.copy(pdfProblem = null) }

    fun openArticle(page: PageCapture, andPlay: Boolean) {
        val text = Json.encodeToString(page.article)
        val title = page.article.title.ifBlank { page.article.site }
        // The page itself says this, and it is opened again later.
        val url = pageAddress(page.url) ?: ui.value.pageUrl
        viewModelScope.launch {
            val known = app.documents.findByUrl(url)
            if (known?.text == text) {
                present(known, andPlay)
            } else {
                // An article that has changed, or that was only a preview before, stays the same item.
                val id = known?.id ?: UUID.randomUUID().toString()
                mutableUi.update {
                    it.copy(screen = Screen.READER, open = OpenText(id, title, text, isNew = true, url, andPlay), isBeside = false)
                }
            }
            setDraft("")
        }
    }

    private fun StoredDocument.toOpenText() = OpenText(id, title, text, isNew = false, url, isPdf = isPdf)

    fun load(open: OpenText): HostMessage =
        if (open.isPdf) {
            HostMessage.LoadPdf(open.id, settings.value.highlight)
        } else if (open.url == null) {
            // The first line is on the page already, so it is not repeated as a heading.
            HostMessage.LoadText(open.id, title = "", open.text, settings.value.highlight)
        } else {
            HostMessage.LoadArticle(open.id, Json.decodeFromString<Article>(open.text), settings.value.highlight)
        }

    fun onMessage(message: ReaderMessage, host: ReaderHost) {
        val open = ui.value.open
        when (message) {
            ReaderMessage.Ready -> open?.let { host.send(load(it)) }
            is ReaderMessage.Document -> if (message.documentId == open?.id) onDocument(open, message, host)
            is ReaderMessage.Empty -> if (message.documentId == open?.id) giveUp(open, if (open.isPdf) NO_TEXT_IN_PDF else NOTHING_TO_READ)
            is ReaderMessage.Failed ->
                if (message.documentId == open?.id) giveUp(
                    open,
                    when (message.reason) {
                        "PasswordException" -> "This PDF is locked with a password. Save a copy without one and open that."
                        "InvalidPDFException" -> "This PDF is damaged."
                        else -> if (open.isPdf) "Readify couldn't open this PDF." else "Readify couldn't prepare that text. Please try again."
                    },
                )
            is ReaderMessage.Tap -> if (message.documentId == playback.value.documentId) {
                // The engine finds the passage from the block and character.
                engine.seekTo(ReadingPosition(0, message.blockId, message.charInBlock))
                play()
            }
            is ReaderMessage.FollowChanged -> mutableUi.update { it.copy(following = message.following) }
        }
    }

    private fun onDocument(open: OpenText, message: ReaderMessage.Document, host: ReaderHost) {
        // A page that was rebuilt reports the same document again. Playback must not notice.
        if (!open.isNew) return sendSync(host)
        val title = message.title.ifBlank { open.title }
        mutableUi.update { it.copy(open = open.copy(title = title, isNew = false)) }
        if (!open.isPdf) setDraft("")
        viewModelScope.launch {
            // The player holds the text as it was.
            if (playback.value.documentId == open.id) engine.stop()
            val document = StoredDocument(
                open.id, title, open.text, message.chunks, app.documents.load(open.id)?.position, open.url, open.isPdf,
            )
            app.documents.save(document)
            // The user may have moved on while it was being saved.
            if (ui.value.open?.id == open.id) present(document, open.andPlay, ui.value.screen)
            if (message.silentPages > 0) {
                notify(Notice(if (message.silentPages == 1) "1 page has no text to read" else "${message.silentPages} pages have no text to read"))
            }
        }
    }

    /** Leaves whatever was playing alone. */
    private fun giveUp(open: OpenText, problem: String) {
        if (!open.isPdf) return mutableUi.update { it.copy(screen = Screen.PASTE, open = null, pasteProblem = problem) }
        refusePdf(problem)
        if (open.isNew) viewModelScope.launch(Dispatchers.IO) { app.pdfs.delete(open.id) }
    }

    /** Android ended the page. A PDF that was too much for it once would be again. */
    fun pageCrashed(): Boolean {
        val open = ui.value.open?.takeIf { it.isPdf && it.isNew } ?: return true
        giveUp(open, "This PDF is too large for your phone's memory.")
        return false
    }

    fun sendSync(host: ReaderHost) {
        val state = playback.value
        val sync = state.sync ?: return
        host.send(HostMessage.Sync(state.documentId ?: return, sync))
    }

    fun play() {
        val state = playback.value
        val isPaid = settings.value.activeProvider != ProviderId.DEVICE
        if (isPaid && state.remainingChars > COST_WARNING_CHARS && costAcceptedFor != state.documentId) {
            engine.pause()
            mutableUi.update { it.copy(costWarningChars = state.remainingChars) }
        } else {
            engine.play()
        }
    }

    fun answerCostWarning(accepted: Boolean) {
        mutableUi.update { it.copy(costWarningChars = null) }
        if (!accepted) return
        costAcceptedFor = playback.value.documentId
        engine.play()
    }

    fun setBlockAds(isOn: Boolean) = app.settings.update { it.copy(blockAds = isOn) }

    fun pause() = engine.pause()

    fun next() = engine.next()

    fun previous() = engine.previous()

    fun setSpeed(speed: Float) {
        app.settings.update { it.copy(speed = speed) }
        engine.setSpeed(settings.value.speed)
    }

    /** Only when the user asks: it changes who receives the text and who charges for it. */
    fun usePhoneVoice() {
        app.settings.update { it.copy(activeProvider = ProviderId.DEVICE) }
        viewModelScope.launch {
            engine.setVoice(app.voice())
            engine.play()
        }
    }

    fun formFor(provider: ProviderId): SettingsForm {
        val voice = settings.value.voice(provider)
        return SettingsForm(provider, key = "", settings.value.openAiBaseUrl, voice, voice.model)
    }

    suspend fun save(form: SettingsForm): SettingsResult {
        problemWith(form)?.let { return it }
        if (form.key.isNotBlank()) app.secrets.put(form.provider, form.key.trim())
        app.settings.update { form.applyTo(it) }
        engine.setVoice(app.voice())
        return SettingsResult("Saved.", saved = true)
    }

    /** Tries what is typed, without saving it. */
    suspend fun test(form: SettingsForm): SettingsResult {
        problemWith(form)?.let { return it }
        val result = providerFor(form).testConnection()
        return SettingsResult(result.fold({ it }, { it.message ?: "That didn't work." }))
    }

    /** With what is typed, without saving it. */
    suspend fun voices(form: SettingsForm): Result<List<VoiceInfo>> {
        problemWith(form)?.let { return Result.failure(IOException(it.message)) }
        return try {
            Result.success(providerFor(form).listVoices())
        } catch (e: IOException) {
            Result.failure(e)
        }
    }

    /** Changes the voice in use. The passage being read starts again in it. */
    fun chooseVoice(voice: VoiceInfo) {
        app.settings.update { it.withVoice(it.activeProvider, voice.toSettings(it.activeProvider, it.voice(it.activeProvider).model)) }
        viewModelScope.launch { engine.setVoice(app.voice()) }
    }

    private suspend fun providerFor(form: SettingsForm) = app.provider(
        form.applyTo(settings.value),
        form.key.trim().ifEmpty { app.secrets.get(form.provider).orEmpty() },
    )

    suspend fun hasKey(provider: ProviderId) = app.secrets.get(provider) != null

    suspend fun removeKey(provider: ProviderId) {
        app.secrets.remove(provider)
        engine.setVoice(app.voice())
    }

    suspend fun clearAudio() = app.audioCache.clear()

    private suspend fun problemWith(form: SettingsForm): SettingsResult? {
        if (form.provider != ProviderId.OPENAI_COMPAT) return null
        val verdict = withContext(Dispatchers.IO) { app.endpointPolicy.check(form.address.trim()) }
        return when (verdict) {
            EndpointVerdict.OK -> null
            EndpointVerdict.NEEDS_LOCAL_PERMISSION ->
                if (isLocalNetworkGranted(app)) null else SettingsResult(LOCAL_NETWORK_REFUSED, needsLocalPermission = true)
            EndpointVerdict.INSECURE ->
                SettingsResult("Use an https:// address. Plain http:// only works for this phone and your own network.")
            EndpointVerdict.INVALID -> SettingsResult("That address isn't valid or can't be found.")
        }
    }

    private fun SettingsForm.applyTo(settings: Settings) = settings
        .copy(
            activeProvider = provider,
            openAiBaseUrl = if (provider == ProviderId.OPENAI_COMPAT) address.trim() else settings.openAiBaseUrl,
        )
        .withVoice(provider, voice.copy(model = model.trim()))

    private companion object {
        const val TITLE_CHARS = 60
        const val NOTICE_TITLE_CHARS = 40
        const val NOTHING_TO_READ = "There's no readable text in that."
        const val NO_TEXT_IN_PDF = "It has no text to read, only pictures of pages. A scanning app with text recognition (OCR) can add the text."
    }
}

fun VoiceInfo.toSettings(provider: ProviderId, model: String) =
    // Only Speechify is told the language. The others take it from the voice or the text.
    VoiceSettings(id, model, if (provider == ProviderId.SPEECHIFY) locale else "", name)

/** Says what went wrong and who can fix it. */
fun PlaybackStatus.Failed.explain(): String {
    val name = provider.displayName
    return when (kind) {
        Kind.AUTH -> "$name didn't accept your key. Check it in Settings."
        Kind.QUOTA -> "Your $name account is out of credit."
        Kind.RATE_LIMIT -> "$name is asking Readify to slow down. Try again shortly."
        Kind.NETWORK -> "Readify couldn't reach $name."
        Kind.LOCAL_NETWORK_BLOCKED -> "$LOCAL_NETWORK_REFUSED."
        Kind.BAD_REQUEST -> "$name refused the request. Check the voice, model and address in Settings."
        Kind.BAD_RESPONSE -> "$name didn't send back playable audio."
    }
}
