package io.github.nomadcxx.readify.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.nomadcxx.readify.web.BrowserHost
import io.github.nomadcxx.readify.web.BrowserState
import io.github.nomadcxx.readify.web.PageCapture
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** After this the user sees the page, however busy it still is. */
private const val LONGEST_COVER_MS = 15_000L

@Composable
fun BrowserScreen(model: ReadifyViewModel, onClose: () -> Unit) {
    val ui by model.ui.collectAsState()
    var rebuilt by remember { mutableIntStateOf(0) }
    // Only what the user opens makes a new browser. Following links changes the address alone.
    key(rebuilt, ui.pageRequest) { Browser(model, ui.pageUrl, onClose, onRebuild = { rebuilt++ }) }
}

@Composable
private fun Browser(model: ReadifyViewModel, startUrl: String, onClose: () -> Unit, onRebuild: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = remember { BrowserHost(context, startUrl, model.settings.value.blockAds, model::downloadPdf) }
    val page by host.state.collectAsState()
    val ui by model.ui.collectAsState()
    val isCovered = ui.isPageCovered
    val playback by model.playback.collectAsState()
    var found by remember { mutableStateOf<PageCapture?>(null) }
    var hasLooked by remember { mutableStateOf(false) }

    LaunchedEffect(page.url) {
        model.visited(page.url)
        found = null
        hasLooked = false
    }
    // Pages go on adding text after they have loaded, so look again a little later.
    LaunchedEffect(page.visit) {
        if (page.visit == 0 || page.hasCrashed) return@LaunchedEffect
        val waits = listOf(400L, 1_200L, 3_000L)
        for ((turn, wait) in waits.withIndex()) {
            delay(wait)
            val before = found
            val now = host.capture()
            found = now
            hasLooked = true
            if (!model.ui.value.isPageCovered || now == null) continue
            // A notice that cuts the article short can come late, so wait until nothing changes.
            val hasSettled = now == before && host.state.value.progress == 100
            if (now.isWholeArticle && (hasSettled || turn == waits.lastIndex)) return@LaunchedEffect model.openArticle(now, andPlay = false)
        }
        // A page that is still loading gets another turn when it is done.
        if (host.state.value.progress == 100) model.uncoverPage()
    }
    LaunchedEffect(isCovered, page.hasFailed) {
        if (!page.hasFailed) delay(LONGEST_COVER_MS)
        model.uncoverPage()
    }
    val askForNotifications = rememberNotificationRequest()
    val retry = if (page.hasCrashed) onRebuild else host::reload
    BackHandler { if (page.canGoBack && !page.hasCrashed) host.view.goBack() else onClose() }

    Column(Modifier.fillMaxSize()) {
        AddressBar(page, onClose, retry)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!page.hasCrashed) AndroidView({ host.view }, Modifier.fillMaxSize(), onRelease = { host.destroy() })
            if (page.hasFailed) PageFailed(retry) else if (isCovered) ArticleOutline()
        }
        if (isCovered) GettingCard(siteOf(page.url), model::uncoverPage) else ListenCard(
            page = page,
            found = found,
            hasLooked = hasLooked,
            speed = playback.speed,
            onSignIn = host::open,
            onListen = {
                askForNotifications()
                scope.launch {
                    // The page may have changed since the user read what the card says about it.
                    val now = host.capture()
                    if (now != null && now.canBeRead && now.isPreview == found?.isPreview) model.openArticle(now, andPlay = true) else found = now
                }
            },
        )
    }
}

@Composable
private fun AddressBar(page: BrowserState, onClose: () -> Unit, onReload: () -> Unit) = Column {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        ActionIcon(Icons.Clear, "Close page", onClick = onClose)
        Surface(Modifier.weight(1f).padding(horizontal = 4.dp), MaterialTheme.shapes.small, colors.surfaceContainerHigh) {
            Row(
                Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp),
                Arrangement.Center,
                Alignment.CenterVertically,
            ) {
                Icon(Icons.Lock, "Secure connection", Modifier.size(14.dp), colors.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text(siteOf(page.url), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            }
        }
        ActionIcon(Icons.Reload, "Reload page", onClick = onReload)
    }
    if (page.progress < 100 && !page.hasFailed) ReadingProgress(page.progress / 100f, Modifier.height(2.dp)) else Spacer(Modifier.height(2.dp))
}

@Composable
private fun PageFailed(onRetry: () -> Unit) = Column(
    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(32.dp),
    Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    Alignment.CenterHorizontally,
) {
    Text("This page couldn't be opened", style = MaterialTheme.typography.titleMedium)
    Text(
        "Check the address and your connection.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    OutlinedButton(onClick = onRetry) { Text("Try again") }
}

/** Stands in for the article while it is fetched, in the shape the reader will have. */
@Composable
private fun ArticleOutline() {
    val colors = MaterialTheme.colorScheme
    val pulse by rememberInfiniteTransition(label = "outline")
        .animateFloat(0.45f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse")
    Column(
        Modifier.fillMaxSize().background(colors.background)
            // The page underneath must not be touched by accident.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            .padding(horizontal = 20.dp, vertical = 24.dp).graphicsLayer { alpha = pulse }.clearAndSetSemantics { },
        Arrangement.spacedBy(14.dp),
    ) {
        @Composable
        fun bar(width: Float, height: Int = 14) =
            Box(Modifier.fillMaxWidth(width).height(height.dp).background(colors.surfaceContainerHigh, MaterialTheme.shapes.extraSmall))
        bar(0.4f, 12)
        bar(0.9f, 28)
        bar(0.6f, 28)
        for (paragraph in listOf(listOf(1f, 0.94f, 0.97f, 0.7f), listOf(0.96f, 1f, 0.91f, 0.98f, 0.45f), listOf(1f, 0.93f, 0.6f))) {
            Spacer(Modifier.height(6.dp))
            paragraph.forEach { bar(it) }
        }
    }
}

@Composable
private fun GettingCard(site: String, onShowPage: () -> Unit) = BottomCard {
    Column(Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        Text("Getting the article", style = MaterialTheme.typography.titleMedium)
        Text(
            "From $site. It opens here, ready to play.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    OutlinedButton(onShowPage, Modifier.fillMaxWidth().heightIn(min = 56.dp), shape = MaterialTheme.shapes.medium) {
        Text("Show page")
    }
}

/** Where the player will be. */
@Composable
private fun BottomCard(content: @Composable ColumnScope.() -> Unit) = Surface(
    Modifier.fillMaxWidth().padding(12.dp),
    MaterialTheme.shapes.large,
    shadowElevation = 12.dp,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
) { Column(Modifier.animateContentSize().padding(16.dp), Arrangement.spacedBy(14.dp), content = content) }

/** Says what would be read before anything is. */
@Composable
private fun ListenCard(
    page: BrowserState,
    found: PageCapture?,
    hasLooked: Boolean,
    speed: Float,
    onSignIn: (String) -> Unit,
    onListen: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val hasText = found != null && found.chars > 0
    val canListen = found != null && found.canBeRead && !page.hasFailed
    val signInUrl = found?.takeIf { it.isPreview }?.trustedSignInUrl(page.url)
    val (title, detail) = when {
        page.hasFailed -> "No page to read" to null
        !hasLooked -> "Looking for the article" to null
        found?.isSignIn == true -> "Sign in to this site" to "Readify doesn't look at what you type here."
        found == null -> "Readify couldn't read this page" to "Reload it, or copy the text and paste it instead."
        found.chars > PageCapture.MAX_CHARS -> "This page is too long" to "Readify can read up to ${format(PageCapture.MAX_CHARS)} characters at once."
        found.isPreview && hasText ->
            "Only a preview is free" to "Sign in to hear all of it. The preview takes about ${listeningTime(found.chars, speed)}."
        found.isPreview -> "This one is for subscribers" to "Sign in to the site to hear it."
        hasText -> found.article.title.ifBlank { siteOf(page.url) } to "About ${listeningTime(found.chars, speed)}"
        else -> "No article here" to "Open one to listen to it."
    }

    BottomCard {
        Column(Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Text(detail, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (signInUrl != null) {
                MainButton({ onSignIn(signInUrl) }, Modifier.weight(1f)) { Text("Sign in") }
            }
            if (canListen && found.isPreview) {
                OutlinedButton(onListen, Modifier.weight(1f).heightIn(min = 56.dp), shape = MaterialTheme.shapes.medium) {
                    Text("Hear preview")
                }
            } else if (canListen) {
                MainButton(onListen, Modifier.weight(1f)) {
                    Icon(Icons.Play, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Listen")
                }
            }
        }
    }
}
