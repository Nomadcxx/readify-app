package io.github.nomadcxx.readify.ui

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.nomadcxx.readify.R
import io.github.nomadcxx.readify.data.LibraryItem
import io.github.nomadcxx.readify.playback.PlaybackState
import io.github.nomadcxx.readify.playback.PlaybackStatus
import io.github.nomadcxx.readify.web.pageLink

/** Everything saved to listen to, with what plays next at the top. */
@Composable
fun HomeScreen(model: ReadifyViewModel) {
    val library by model.library.collectAsState()
    val playback by model.playback.collectAsState()
    val askForNotifications = rememberNotificationRequest()
    val play = { id: String ->
        if (!playback.wantsSound) askForNotifications()
        model.playItem(id)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
            Arrangement.SpaceBetween,
            Alignment.CenterVertically,
        ) {
            Image(painterResource(R.drawable.wordmark), "Readify", Modifier.semantics { heading() })
            ActionIcon(Icons.Settings, "Settings") { model.show(Screen.SETTINGS) }
        }
        AddBar(model)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // Null until the list has been read, which must not look like an empty one.
            library?.let { if (it.isEmpty()) NothingSaved() else Library(it, playback, model, play) }
            Notices(model, Modifier.align(Alignment.BottomCenter))
        }
        playback.documentId?.let { id -> MiniPlayer(playback, onOpen = { model.openItem(id) }, onPlay = { play(id) }) }
    }
}

fun clipboardText(context: Context): String? =
    context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()

@Composable
private fun AddBar(model: ReadifyViewModel) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = { model.show(Screen.PASTE) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerHigh,
    ) {
        Row(Modifier.heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Add a link or text", Modifier.weight(1f), color = colors.onSurfaceVariant)
            ActionIcon(Icons.Pdf, "Open a PDF", onClick = rememberPdfPicker(model))
            ActionIcon(Icons.Paste, "Paste") {
                val text = clipboardText(context).orEmpty()
                // A pasted link has nothing to check or change, so it opens at once.
                if (pageLink(text) != null) return@ActionIcon model.listen(text)
                model.show(Screen.PASTE)
                if (text.isNotBlank()) model.setDraft(text)
            }
        }
    }
}

/** Opens the phone's own file picker. */
@Composable
fun rememberPdfPicker(model: ReadifyViewModel): () -> Unit {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file -> file?.let(model::openPdf) }
    return {
        try {
            picker.launch(arrayOf("application/pdf"))
        } catch (_: ActivityNotFoundException) {
            // Some phones have no file picker. Sharing a PDF still works.
        }
    }
}

@Composable
fun PdfProblem(problem: String, onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text("This PDF can't be opened") },
    text = { Text(problem) },
    confirmButton = { TextButton(onClose) { Text("OK") } },
)

@Composable
private fun NothingSaved() = Column(
    Modifier.fillMaxSize().padding(horizontal = 40.dp),
    Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    Alignment.CenterHorizontally,
) {
    Text("Your list is empty", style = MaterialTheme.typography.titleMedium)
    Text(
        "Share an article or a PDF from another app and pick Readify, or add one above. It stays here until you remove it.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun Library(library: List<LibraryItem>, playback: PlaybackState, model: ReadifyViewModel, onPlay: (String) -> Unit) {
    val queue = remember(library) { library.filter { it.queuePlace != null }.sortedBy { it.queuePlace } }
    val others = remember(library) { library.filter { it.queuePlace == null } }

    // The room at the end lets the last item be scrolled clear of a notice.
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 72.dp)) {
        if (queue.isNotEmpty()) {
            item("up next") { Heading("Up next", listeningTime(queue.sumOf { it.leftChars }, playback.speed)) }
            items(queue, { it.id }) { Item(it, playback, model, onPlay, isFirst = it === queue.first()) }
        }
        if (others.isNotEmpty()) {
            item("list") { Heading("Your list") }
            items(others, { it.id }) { Item(it, playback, model, onPlay) }
        }
    }
}

@Composable
private fun LazyItemScope.Heading(title: String, detail: String? = null) = Row(
    Modifier.animateItem().fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp),
    Arrangement.SpaceBetween,
    Alignment.Bottom,
) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    if (detail != null) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun LazyItemScope.Item(
    item: LibraryItem,
    playback: PlaybackState,
    model: ReadifyViewModel,
    onPlay: (String) -> Unit,
    isFirst: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    // Not saved with the list, or an item brought back by Undo would still be swiped away.
    val swipe = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled) { it * 0.4f } }
    SwipeToDismissBox(
        state = swipe,
        modifier = Modifier.animateItem(),
        enableDismissFromStartToEnd = false,
        onDismiss = { model.remove(item.id, item.title) },
        backgroundContent = {
            Row(
                Modifier.fillMaxSize().background(colors.error).padding(horizontal = 24.dp).clearAndSetSemantics { },
                Arrangement.End,
                Alignment.CenterVertically,
            ) { Icon(Icons.Remove, null, Modifier.size(22.dp), colors.background) }
        },
    ) {
        val isCurrent = playback.documentId == item.id
        val isStarted = isCurrent && !item.isFinished || item.readChars > 0
        val progress = if (isCurrent && !item.isFinished) playback.progress else item.progress
        Row(
            Modifier.fillMaxWidth().background(colors.background).clickable(onClickLabel = "open") { model.openItem(item.id) }
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            PlayRing(item, if (isStarted) progress else 0f, isPlaying = isCurrent && playback.wantsSound) { onPlay(item.id) }
            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                Text(
                    item.title,
                    color = if (isCurrent) colors.onPrimaryContainer else if (item.isFinished) colors.onSurfaceVariant else colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                )
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                    val style = MaterialTheme.typography.bodySmall
                    Text(item.source, Modifier.weight(1f), colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
                    val left = if (isCurrent && !item.isFinished) playback.remainingChars else item.leftChars
                    val time = listeningTime(left, playback.speed)
                    Text(if (item.isFinished) "Finished" else if (isStarted) "$time left" else time, color = colors.onSurfaceVariant, style = style)
                }
            }
            ItemMenu(item, model, isPlaying = isCurrent && playback.wantsSound, isFirst)
        }
    }
}

/** How much has been heard, around the button that goes on from there. */
@Composable
private fun PlayRing(item: LibraryItem, progress: Float, isPlaying: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick),
        Alignment.Center,
    ) {
        CircularProgressIndicator(
            progress = { progress },
            modifier = Modifier.size(42.dp).clearAndSetSemantics { }, // The time left says the same.
            color = colors.onPrimaryContainer,
            strokeWidth = 3.dp,
            trackColor = colors.surfaceContainerHighest,
            gapSize = 0.dp,
        )
        val label = "${if (isPlaying) "Pause" else if (item.isFinished) "Play again" else "Play"} ${item.title}"
        Icon(
            if (isPlaying) Icons.Pause else if (item.isFinished) Icons.Check else Icons.Play,
            label,
            Modifier.size(16.dp),
            if (item.isFinished) colors.onSurfaceVariant else colors.onSurface,
        )
    }
}

@Composable
private fun ItemMenu(item: LibraryItem, model: ReadifyViewModel, isPlaying: Boolean, isFirst: Boolean) = Box {
    var isOpen by remember { mutableStateOf(false) }

    @Composable
    fun choice(label: String, icon: ImageVector, action: () -> Unit) = DropdownMenuItem(
        text = { Text(label) },
        onClick = {
            isOpen = false
            action()
        },
        leadingIcon = { Icon(icon, null, Modifier.size(20.dp)) },
    )

    ActionIcon(Icons.More, "More for ${item.title}") { isOpen = true }
    DropdownMenu(isOpen, { isOpen = false }, shape = MaterialTheme.shapes.medium) {
        // What is playing cannot also come next.
        if (!isPlaying) {
            if (!isFirst) choice("Play next", Icons.Next) { model.enqueue(item.id, first = true) }
            if (item.queuePlace == null) choice("Add to Up next", Icons.Queue) { model.enqueue(item.id) }
            else choice("Take out of Up next", Icons.Clear) { model.dequeue(item.id) }
        }
        item.url?.takeIf { !item.isPdf }?.let { url -> choice("Open web page", Icons.Web) { model.openPage(url) } }
        choice("Remove", Icons.Remove) { model.remove(item.id, item.title) }
    }
}

@Composable
private fun MiniPlayer(playback: PlaybackState, onOpen: () -> Unit, onPlay: () -> Unit) = Surface(
    onClick = onOpen,
    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
    shape = MaterialTheme.shapes.large,
    shadowElevation = 12.dp,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
) {
    val colors = MaterialTheme.colorScheme
    val status = playback.status
    Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 14.dp), Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text(playback.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (status is PlaybackStatus.Failed) status.explain() else "${listeningTime(playback.remainingChars, playback.speed)} left",
                    color = if (status is PlaybackStatus.Failed) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(Modifier.size(12.dp))
            FilledIconButton(onPlay, Modifier.size(48.dp)) {
                Icon(if (playback.wantsSound) Icons.Pause else Icons.Play, if (playback.wantsSound) "Pause" else "Play", Modifier.size(22.dp))
            }
        }
        ReadingProgress(playback.progress, Modifier.padding(end = 8.dp))
    }
}

val PlaybackState.wantsSound get() = status == PlaybackStatus.Playing || status is PlaybackStatus.Buffering

private val LibraryItem.leftChars get() = (if (isFinished) totalChars else totalChars - readChars).coerceIn(0, totalChars)

private val LibraryItem.progress get() = if (totalChars == 0) 0f else (readChars.toFloat() / totalChars).coerceIn(0f, 1f)

private val LibraryItem.source get() = url?.let(::siteOf) ?: if (isPdf) "PDF" else "Pasted text"
