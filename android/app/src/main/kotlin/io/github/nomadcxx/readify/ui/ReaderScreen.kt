package io.github.nomadcxx.readify.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.playback.PlaybackState
import io.github.nomadcxx.readify.playback.PlaybackStatus
import io.github.nomadcxx.readify.playback.Waiting
import io.github.nomadcxx.readify.reader.HostMessage
import io.github.nomadcxx.readify.reader.ReaderHost
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun ReaderScreen(model: ReadifyViewModel) {
    val ui by model.ui.collectAsState()
    val playback by model.playback.collectAsState()
    val library by model.library.collectAsState()
    var rebuilt by remember { mutableIntStateOf(0) }
    val open = ui.open
    val isCurrent = playback.documentId == open?.id
    val isQueued = library?.find { it.id == open?.id }?.queuePlace != null

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ActionIcon(Icons.Back, "Back to your list") { model.show(Screen.HOME) }
            Spacer(Modifier.weight(1f))
            if (open != null && !open.isNew && !(isCurrent && playback.wantsSound)) {
                if (isQueued) ActionIcon(Icons.Queued, "Take out of Up next") { model.dequeue(open.id) }
                else ActionIcon(Icons.Queue, "Add to Up next") { model.enqueue(open.id) }
            }
            open?.url?.takeIf { !open.isPdf }?.let { url -> ActionIcon(Icons.Web, "Open web page") { model.openPage(url) } }
            if (open != null && !open.isNew) ActionIcon(Icons.Remove, "Remove") { model.remove(open.id, open.title) }
            ActionIcon(Icons.Settings, "Settings") { model.show(Screen.SETTINGS) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(rebuilt, open?.id) { ReaderPage(model, ui.following, isPdf = open?.isPdf == true, onCrashed = { if (model.pageCrashed()) rebuilt++ }) }
            Notices(model, Modifier.align(Alignment.BottomCenter))
        }
        if (ui.isBeside && !isCurrent && open != null) {
            BesideCard(playback, isQueued, onPlay = { model.playItem(open.id) }, onQueue = { model.enqueue(open.id) })
        } else {
            // Until a new text is ready the player still holds the last one, which Play must not start.
            PlayerCard(model, if (isCurrent) playback else PlaybackState(speed = playback.speed))
        }
    }
}

@Composable
private fun ReaderPage(model: ReadifyViewModel, following: Boolean, isPdf: Boolean, onCrashed: () -> Unit) {
    val context = LocalContext.current
    val host = remember { ReaderHost(context, isPdf) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(host) {
        launch {
            host.crashed.first { it }
            onCrashed()
        }
        host.messages.collect { model.onMessage(it, host) }
    }
    // Stops while the reader is hidden, and sends the current place at once when it returns.
    LaunchedEffect(host, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.playback.map { it.documentId to it.sync }.distinctUntilChanged().collect { model.sendSync(host) }
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ host.view }, Modifier.fillMaxSize(), onRelease = { host.destroy() })
        if (!isPdf) {
            // Text fades out under the player instead of being cut off by it. On a white page that looks like dirt.
            val background = MaterialTheme.colorScheme.background
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(28.dp)
                    .background(Brush.verticalGradient(listOf(background.copy(alpha = 0f), background))),
            )
        }
        if (!following) {
            Button(
                onClick = { host.send(HostMessage.ResumeFollow) },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp),
            ) {
                Icon(Icons.Follow, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Follow Reading")
            }
        }
    }
}

/** Opening an article does not stop the one being heard, so the user says what happens. */
@Composable
private fun BesideCard(playback: PlaybackState, isQueued: Boolean, onPlay: () -> Unit, onQueue: () -> Unit) = Surface(
    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
    MaterialTheme.shapes.large,
    shadowElevation = 12.dp,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
) {
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp)) {
        if (playback.documentId != null) {
            Column(Modifier.padding(horizontal = 4.dp)) {
                Text(if (playback.wantsSound) "You're listening to" else "You were listening to", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Text(playback.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onPlay, Modifier.weight(1f).heightIn(min = 56.dp), shape = MaterialTheme.shapes.medium) { Text("Play now") }
            MainButton(onQueue, Modifier.weight(1f), enabled = !isQueued) { Text(if (isQueued) "In Up next" else "Play later") }
        }
    }
}

@Composable
private fun PlayerCard(model: ReadifyViewModel, playback: PlaybackState) {
    val status = playback.status
    val settings by model.settings.collectAsState()
    val provider = settings.activeProvider
    var isSlow by remember { mutableStateOf(false) }
    val isWaitingForProvider = status == PlaybackStatus.Buffering(Waiting.PROVIDER)
    LaunchedEffect(isWaitingForProvider) {
        isSlow = false
        if (isWaitingForProvider) {
            delay(SLOW_PROVIDER_MS)
            isSlow = true
        }
    }
    var isChoosingVoice by remember { mutableStateOf(false) }
    var isChoosingSpeed by remember { mutableStateOf(false) }
    val problem = when {
        playback.startRefused -> "Android stopped Readify from starting in the background. Press Play to go on."
        status is PlaybackStatus.Failed -> status.explain()
        status == PlaybackStatus.Buffering(Waiting.NO_CONNECTION) -> "You're offline. Reading goes on when the connection is back."
        isSlow -> "${provider.displayName} is taking a long time."
        else -> null
    }
    val colors = MaterialTheme.colorScheme

    Surface(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        MaterialTheme.shapes.large,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.animateContentSize().padding(12.dp), Arrangement.spacedBy(12.dp)) {
            if (problem != null) {
                val offersPhoneVoice = provider != ProviderId.DEVICE && (isSlow || status is PlaybackStatus.Failed)
                Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp)) {
                    Text(
                        problem,
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = if (status is PlaybackStatus.Failed) colors.error else colors.onSurface,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (offersPhoneVoice) {
                        FilledTonalButton(onClick = model::usePhoneVoice, Modifier.padding(top = 8.dp)) {
                            Text("Use the phone's voice instead")
                        }
                    }
                }
            }
            VoiceButton(settings.voice(provider).label(provider), describe(provider, status, playback.billedChars)) {
                isChoosingVoice = true
            }
            Transport(model, playback) { isChoosingSpeed = true }
            Column(Modifier.padding(horizontal = 8.dp), Arrangement.spacedBy(8.dp)) {
                ReadingProgress(playback.progress)
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), Arrangement.SpaceBetween) {
                    val style = MaterialTheme.typography.bodySmall
                    if (playback.documentId == null) {
                        Text("Getting it ready", color = colors.onSurfaceVariant, style = style)
                    } else {
                        Text("Passage ${(playback.position?.chunkIndex ?: 0) + 1} of ${maxOf(1, playback.passages)}", color = colors.onSurfaceVariant, style = style)
                        Text("${listeningTime(playback.remainingChars, playback.speed)} left", color = colors.onSurfaceVariant, style = style)
                    }
                }
            }
        }
    }

    if (isChoosingSpeed) SpeedSheet(playback.speed, model::setSpeed) { isChoosingSpeed = false }
    if (isChoosingVoice) {
        VoiceSheet(
            title = "${provider.displayName} voices",
            model = settings.voice(provider).model,
            chosen = settings.voice(provider).voiceId,
            load = { model.voices(model.formFor(provider)) },
            onPick = model::chooseVoice,
            onClose = { isChoosingVoice = false },
        )
    }
}

private fun describe(provider: ProviderId, status: PlaybackStatus, billedChars: Int) = when {
    status == PlaybackStatus.Buffering(Waiting.PROVIDER) -> "Waiting for ${provider.displayName}"
    billedChars > 0 -> "${provider.displayName}, ${format(billedChars)} characters charged"
    else -> provider.displayName
}

@Composable
private fun VoiceButton(name: String, detail: String, onClick: () -> Unit) = Surface(
    onClick = onClick,
    modifier = Modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
) {
    Row(
        Modifier.semantics { onClick("change voice", null) }.padding(horizontal = 12.dp, vertical = 8.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        VoiceAvatar(name, 38.dp)
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(
                detail,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Icon(Icons.Expand, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The equal weights either side keep Play in the middle. */
@Composable
private fun Transport(model: ReadifyViewModel, playback: PlaybackState, onSpeed: () -> Unit) {
    val status = playback.status
    val wantsSound = playback.wantsSound
    val askForNotifications = rememberNotificationRequest()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            FilledTonalButton(
                onClick = onSpeed,
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Speed, ${speedLabel(playback.speed)}" },
                contentPadding = PaddingValues(horizontal = 14.dp),
                colors = ButtonDefaults.filledTonalButtonColors(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface),
            ) { Text(speedLabel(playback.speed), maxLines = 1) }
        }
        ActionIcon(Icons.Previous, "Previous passage", onClick = model::previous)
        Box(Modifier.padding(horizontal = 14.dp).size(68.dp), Alignment.Center) {
            FilledIconButton(
                onClick = {
                    if (wantsSound) {
                        model.pause()
                    } else {
                        askForNotifications()
                        model.play()
                    }
                },
                modifier = Modifier.size(60.dp),
                enabled = playback.documentId != null,
            ) {
                Crossfade(wantsSound, label = "play") {
                    val label = if (it) "Pause" else if (status is PlaybackStatus.Failed) "Try again" else "Play"
                    Icon(if (it) Icons.Pause else Icons.Play, label, Modifier.size(26.dp))
                }
            }
            if (status is PlaybackStatus.Buffering) {
                CircularProgressIndicator(Modifier.size(68.dp), MaterialTheme.colorScheme.onPrimaryContainer, strokeWidth = 2.5.dp)
            }
        }
        ActionIcon(Icons.Next, "Next passage", onClick = model::next)
        Spacer(Modifier.weight(1f))
    }
}

@Composable
fun CostWarning(chars: Int, answer: (Boolean) -> Unit) = AlertDialog(
    onDismissRequest = { answer(false) },
    title = { Text("This is a long text") },
    text = {
        Text("${format(chars)} characters are left. Your provider may charge for each one that is read.")
    },
    confirmButton = { TextButton(onClick = { answer(true) }) { Text("Listen anyway") } },
    dismissButton = { TextButton(onClick = { answer(false) }) { Text("Cancel") } },
)

private const val SLOW_PROVIDER_MS = 10_000L
