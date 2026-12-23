package io.github.nomadcxx.readify.ui

import android.content.ClipboardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.nomadcxx.readify.R
import io.github.nomadcxx.readify.playback.PlaybackState
import io.github.nomadcxx.readify.web.pageLink

@Composable
fun PasteScreen(model: ReadifyViewModel) {
    val ui by model.ui.collectAsState()
    val draft by model.draft.collectAsState()
    val playback by model.playback.collectAsState()
    val link = remember(draft) { pageLink(draft) }
    val askForNotifications = rememberNotificationRequest()

    Column(Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, bottom = 16.dp), Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Image(painterResource(R.drawable.wordmark), "Readify", Modifier.semantics { heading() })
            ActionIcon(Icons.Settings, "Settings") { model.show(Screen.SETTINGS) }
        }
        if (playback.documentId != null && ui.open != null) ContinueCard(playback) { model.show(Screen.READER) }
        // A pasted link has nothing to check or change, so it opens at once.
        val paste = { text: String -> if (pageLink(text) != null) model.listen(text) else model.setDraft(text) }
        DraftCard(draft, link, playback.speed, model::setDraft, paste, Modifier.weight(1f))
        ui.pasteProblem?.let {
            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        }
        MainButton(
            onClick = {
                if (link == null) askForNotifications()
                model.listen(draft)
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = draft.isNotBlank(),
        ) {
            Icon(if (link == null) Icons.Play else Icons.Web, null, Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(if (link == null) "Listen" else "Open page")
        }
    }
}

@Composable
private fun ContinueCard(playback: PlaybackState, onClick: () -> Unit) = Surface(
    onClick = onClick,
    shape = MaterialTheme.shapes.medium,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
) {
    Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(10.dp)) {
        Text(playback.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        ReadingProgress(playback.progress)
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text("Continue listening", color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodySmall)
            Text(
                "${listeningTime(playback.remainingChars, playback.speed)} left",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun DraftCard(
    draft: String,
    link: String?,
    speed: Float,
    onChange: (String) -> Unit,
    onPaste: (String) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), MaterialTheme.shapes.large, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp)) {
            BasicTextField(
                value = draft,
                onValueChange = onChange,
                modifier = Modifier.fillMaxWidth().weight(1f).semantics { contentDescription = "Link or text to listen to" },
                textStyle = readingStyle().copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.onPrimaryContainer),
                decorationBox = { field ->
                    Box {
                        if (draft.isEmpty()) Text("Paste a link to an article, or any text, to hear it read aloud.", color = colors.onSurfaceVariant, style = readingStyle())
                        field()
                    }
                },
            )
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                if (draft.isBlank()) {
                    FilledTonalButton(
                        onClick = {
                            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                            clip?.getItemAt(0)?.coerceToText(context)?.let { onPaste(it.toString()) }
                        },
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        Icon(Icons.Paste, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Paste")
                    }
                } else {
                    val words = remember(draft) { Regex("\\S+").findAll(draft).count() }
                    Text(
                        link?.let { "Article on ${siteOf(it)}" }
                            ?: "${format(words)} ${if (words == 1) "word" else "words"}, about ${listeningTime(draft.length, speed)}",
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    ActionIcon(Icons.Clear, "Clear text") { onChange("") }
                }
            }
        }
    }
}

val PlaybackState.progress get() = if (totalChars == 0) 0f else 1f - remainingChars.toFloat() / totalChars
