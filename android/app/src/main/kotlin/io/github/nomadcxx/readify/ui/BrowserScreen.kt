package io.github.nomadcxx.readify.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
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
    val host = remember { BrowserHost(context, startUrl) }
    val page by host.state.collectAsState()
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
        for (wait in listOf(400L, 1_200L, 3_000L)) {
            delay(wait)
            found = host.capture()
            hasLooked = true
        }
    }
    val askForNotifications = rememberNotificationRequest()
    val retry = if (page.hasCrashed) onRebuild else host::reload
    BackHandler { if (page.canGoBack && !page.hasCrashed) host.view.goBack() else onClose() }

    Column(Modifier.fillMaxSize()) {
        AddressBar(page, onClose, retry)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!page.hasCrashed) AndroidView({ host.view }, Modifier.fillMaxSize(), onRelease = { host.destroy() })
            if (page.hasFailed) PageFailed(retry)
        }
        ListenCard(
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
                    if (now != null && now.canBeRead && now.isPreview == found?.isPreview) model.listenTo(now) else found = now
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

/** Says what would be read before anything is, in the place where the player will be. */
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

    Surface(
        Modifier.fillMaxWidth().padding(12.dp),
        MaterialTheme.shapes.large,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.animateContentSize().padding(16.dp), Arrangement.spacedBy(14.dp)) {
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
}
