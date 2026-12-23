package io.github.nomadcxx.readify.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import io.github.nomadcxx.readify.ReadifyApp
import io.github.nomadcxx.readify.data.HighlightSettings
import io.github.nomadcxx.readify.model.ActiveSyncPosition
import io.github.nomadcxx.readify.model.SpeechChunk
import java.io.ByteArrayInputStream
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The extension's defaults, until the app has settings for them. */
@Serializable
data class SkipRules(
    val skipHeadersFooters: Boolean = true,
    val skipUrls: Boolean = true,
    val skipCitations: Boolean = true,
    val skipParentheses: Boolean = false,
    val skipCodeBlocks: Boolean = true,
    val skipTables: Boolean = false,
)

/** These mirror `src/android-reader/protocol.ts`. */
@Serializable
sealed interface HostMessage {
    @Serializable
    @SerialName("load-text")
    data class LoadText(
        val documentId: String,
        val title: String,
        val text: String,
        val highlight: HighlightSettings,
        val skipRules: SkipRules = SkipRules(),
    ) : HostMessage

    @Serializable
    @SerialName("load-article")
    data class LoadArticle(
        val documentId: String,
        val article: Article,
        val highlight: HighlightSettings,
        val skipRules: SkipRules = SkipRules(),
    ) : HostMessage

    /** [path] is where [ReaderHost] serves the file. */
    @Serializable
    @SerialName("load-pdf")
    data class LoadPdf(
        val documentId: String,
        val highlight: HighlightSettings,
        val path: String = "/pdfs/$documentId.pdf",
        val skipRules: SkipRules = SkipRules(),
    ) : HostMessage

    @Serializable
    @SerialName("sync")
    data class Sync(val documentId: String, val position: ActiveSyncPosition) : HostMessage

    @Serializable
    @SerialName("clear")
    data object Clear : HostMessage

    @Serializable
    @SerialName("resume-follow")
    data object ResumeFollow : HostMessage
}

@Serializable
sealed interface ReaderMessage {
    @Serializable
    @SerialName("ready")
    data object Ready : ReaderMessage

    @Serializable
    @SerialName("document")
    data class Document(
        val documentId: String,
        val chunks: List<SpeechChunk>,
        val totalChars: Int,
        /** Only for a PDF. */
        val title: String = "",
        /** Pages of a PDF without any text. */
        val silentPages: Int = 0,
    ) : ReaderMessage

    @Serializable
    @SerialName("empty")
    data class Empty(val documentId: String) : ReaderMessage

    @Serializable
    @SerialName("failed")
    data class Failed(val documentId: String, val reason: String) : ReaderMessage

    @Serializable
    @SerialName("tap")
    data class Tap(val documentId: String, val blockId: String, val charInBlock: Int) : ReaderMessage

    @Serializable
    @SerialName("follow-changed")
    data class FollowChanged(val following: Boolean) : ReaderMessage
}

/** Shows the bundled reader page, which can reach nothing but itself. */
@SuppressLint("SetJavaScriptEnabled")
class ReaderHost(context: Context, isPdf: Boolean = false) {
    private val incoming = Channel<ReaderMessage>(Channel.UNLIMITED)
    private val gone = MutableStateFlow(false)
    private var page: JavaScriptReplyProxy? = null

    val messages: Flow<ReaderMessage> = incoming.receiveAsFlow()

    /** Android has ended the page's process, for example to free memory. This host is finished: make another. */
    val crashed: StateFlow<Boolean> = gone.asStateFlow()

    val view = WebView(context).apply {
        // Shows the app's own background until the page is drawn.
        setBackgroundColor(Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkLoads = true
        if (isPdf) {
            // Its pages have their own sizes, which the phone's text size would pull apart. Pinching enlarges them.
            settings.textZoom = 100
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
        }
        webViewClient = Client(
            WebViewAssetLoader.Builder()
                .addPathHandler(
                    "/pdfs/",
                    WebViewAssetLoader.InternalStoragePathHandler(context, (context.applicationContext as ReadifyApp).pdfs.folder),
                )
                .addPathHandler("/", WebViewAssetLoader.AssetsPathHandler(context))
                .build(),
        )
        WebViewCompat.addWebMessageListener(this, "readifyHost", setOf(ORIGIN)) { _, message, _, isMainFrame, reply ->
            if (isMainFrame) message.data?.let { receive(it, reply) }
        }
        loadUrl("$ORIGIN/index.html")
    }

    /** Dropped if the page is not ready: it asks for its document when it is. */
    fun send(message: HostMessage) {
        page?.postMessage(json.encodeToString(message))
    }

    fun destroy() {
        page = null
        view.destroy()
    }

    private fun receive(data: String, reply: JavaScriptReplyProxy) {
        val message = try {
            json.decodeFromString<ReaderMessage>(data)
        } catch (_: SerializationException) {
            return
        }
        page = reply
        incoming.trySend(message)
    }

    private inner class Client(private val assets: WebViewAssetLoader) : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
            request.url.takeIf(::isBundled)?.let(assets::shouldInterceptRequest)
                ?: WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        /** True refuses the address. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = !isBundled(request.url)

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            page = null
            gone.value = true
            return true
        }
    }

    private fun isBundled(url: Uri) = "${url.scheme}://${url.authority}" == ORIGIN

    @OptIn(ExperimentalSerializationApi::class)
    private companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"

        /** The page needs every field, but rejects null in place of an absent one. */
        val json = Json {
            encodeDefaults = true
            explicitNulls = false
            ignoreUnknownKeys = true
        }
    }
}
