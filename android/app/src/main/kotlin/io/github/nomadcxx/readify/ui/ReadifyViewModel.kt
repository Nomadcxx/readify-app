package io.github.nomadcxx.readify.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.nomadcxx.readify.ReadifyApp
import io.github.nomadcxx.readify.data.ReadingPosition
import io.github.nomadcxx.readify.data.Settings
import io.github.nomadcxx.readify.data.StoredDocument
import io.github.nomadcxx.readify.data.VoiceSettings
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.net.EndpointVerdict
import io.github.nomadcxx.readify.net.isLocalNetworkGranted
import io.github.nomadcxx.readify.playback.PlaybackState
import io.github.nomadcxx.readify.playback.PlaybackStatus
import io.github.nomadcxx.readify.reader.Article
import io.github.nomadcxx.readify.reader.HostMessage
import io.github.nomadcxx.readify.reader.ReaderHost
import io.github.nomadcxx.readify.reader.ReaderMessage
import io.github.nomadcxx.readify.tts.ProviderException.Kind
import io.github.nomadcxx.readify.tts.VoiceInfo
import io.github.nomadcxx.readify.web.PageCapture
import io.github.nomadcxx.readify.web.pageAddress
import io.github.nomadcxx.readify.web.pageLink
import io.github.nomadcxx.readify.web.sharedPageLink
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** [STARTING] shows nothing, for the moment it takes to find what was read last. */
enum class Screen { STARTING, PASTE, READER, BROWSER, SETTINGS }

/** What the reader page shows. [isNew] until the page has cut it into passages and it is saved. */
data class OpenText(
    val id: String,
    val title: String,
    val text: String,
    val isNew: Boolean,
    /** Set for an article from the web, whose [text] is an [Article] as JSON. */
    val url: String? = null,
    val andPlay: Boolean = true,
)

data class UiState(
    val screen: Screen = Screen.STARTING,
    val open: OpenText? = null,
    val following: Boolean = true,
    /** The web page being shown, and where closing it leads. */
    val pageUrl: String = "",
    val pageRequest: Int = 0,
    /** The page was shared to be heard, so it stays covered unless the user has to do something on it. */
    val isPageCovered: Boolean = false,
    val beforePage: Screen = Screen.PASTE,
    /** Shown on the paste screen. */
    val pasteProblem: String? = null,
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

const val COST_WARNING_CHARS = 50_000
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

    init {
        viewModelScope.launch {
            try {
                openLast()
            } finally {
                mutableUi.update { if (it.screen == Screen.STARTING) it.copy(screen = Screen.PASTE) else it }
            }
        }
    }

    private suspend fun openLast() {
        engine.setSpeed(settings.value.speed)
        val document = engine.state.value.documentId?.let { app.documents.load(it) } ?: app.documents.latest() ?: return
        engine.setVoice(app.voice())
        // Something shared may already have been opened.
        if (ui.value.open != null) return
        engine.open(document.id)
        mutableUi.update {
            if (it.open != null) it
            else it.copy(screen = if (it.screen == Screen.STARTING) Screen.READER else it.screen, open = document.toOpenText())
        }
    }

    fun show(screen: Screen) = mutableUi.update { it.copy(screen = screen, pasteProblem = null) }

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
                Screen.STARTING -> Screen.PASTE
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

    fun openArticle(page: PageCapture, andPlay: Boolean) {
        val text = Json.encodeToString(page.article)
        val title = page.article.title.ifBlank { page.article.site }
        // The page itself says this, and it is opened again later.
        val url = pageAddress(page.url) ?: ui.value.pageUrl
        viewModelScope.launch {
            val known = app.documents.findByUrl(url)?.takeIf { it.text == text }
            if (known == null) {
                mutableUi.update {
                    it.copy(screen = Screen.READER, open = OpenText(UUID.randomUUID().toString(), title, text, isNew = true, url, andPlay))
                }
            } else {
                engine.setVoice(app.voice())
                engine.open(known.id)
                mutableUi.update { it.copy(screen = Screen.READER, open = known.toOpenText()) }
                if (andPlay) play()
            }
            setDraft("")
        }
    }

    private fun StoredDocument.toOpenText() = OpenText(id, title, text, isNew = false, url)

    fun load(open: OpenText): HostMessage =
        if (open.url == null) {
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
            is ReaderMessage.Empty -> if (message.documentId == open?.id) giveUp(NOTHING_TO_READ)
            is ReaderMessage.Failed ->
                if (message.documentId == open?.id) giveUp("Readify couldn't prepare that text. Please try again.")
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
        mutableUi.update { it.copy(open = open.copy(isNew = false)) }
        setDraft("")
        viewModelScope.launch {
            app.documents.save(StoredDocument(open.id, open.title, open.text, message.chunks, null, open.url))
            engine.setVoice(app.voice())
            engine.open(open.id)
            if (open.andPlay) play()
        }
    }

    /** Leaves whatever was playing alone. */
    private fun giveUp(problem: String) =
        mutableUi.update { it.copy(screen = Screen.PASTE, open = null, pasteProblem = problem) }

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
        const val NOTHING_TO_READ = "There's no readable text in that."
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
