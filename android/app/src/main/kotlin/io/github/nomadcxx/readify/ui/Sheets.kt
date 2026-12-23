package io.github.nomadcxx.readify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.nomadcxx.readify.tts.VoiceInfo
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedSheet(speed: Float, onChange: (Float) -> Unit, onClose: () -> Unit) =
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp), Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Speed", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Text(speedLabel(speed), color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.headlineSmall)
            }
            @Suppress("DEPRECATION") // The newer one keeps its own value, but the engine owns the speed.
            Slider(
                value = speed,
                onValueChange = { onChange((it * 20).roundToInt() / 20f) },
                modifier = Modifier.semantics {
                    contentDescription = "Speed"
                    stateDescription = speedLabel(speed)
                },
                valueRange = 0.5f..4f,
            )
            FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                for (choice in listOf(0.75f, 1f, 1.25f, 1.5f, 2f, 3f)) {
                    FilterChip(choice == speed, { onChange(choice) }, { Text(speedLabel(choice)) })
                }
            }
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSheet(
    title: String,
    model: String,
    chosen: String,
    load: suspend () -> Result<List<VoiceInfo>>,
    onPick: (VoiceInfo) -> Unit,
    onClose: () -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<Result<List<VoiceInfo>>?>(null) }
    var search by remember { mutableStateOf("") }
    LaunchedEffect(attempt) {
        result = null
        result = load()
    }
    // Some lists do not say which models a voice works with.
    val usable = result?.getOrNull().orEmpty().filter { it.models.isEmpty() || model in it.models }
    val language = LocalLocale.current.platformLocale.language
    val shown = usable
        .filter { "${it.name} ${it.id} ${languageOf(it)}".contains(search.trim(), ignoreCase = true) }
        .sortedBy { it.locale.isNotEmpty() && Locale.forLanguageTag(it.locale).language != language }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f)) {
            Text(
                title,
                Modifier.padding(horizontal = 24.dp).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                placeholder = { Text("Search by name or language") },
                leadingIcon = { Icon(Icons.Search, null, Modifier.size(20.dp)) },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
            )
            val failure = result?.exceptionOrNull()
            when {
                result == null -> Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { CircularProgressIndicator() }
                failure != null -> Column(Modifier.padding(horizontal = 24.dp)) {
                    Text(failure.message ?: "The voices couldn't be loaded.")
                    TextButton(onClick = { attempt++ }) { Text("Try again") }
                }
                else -> LazyColumn(Modifier.fillMaxWidth()) {
                    items(shown, key = { it.id }) { voice ->
                        VoiceRow(voice, voice.id == chosen) {
                            onPick(voice)
                            onClose()
                        }
                    }
                    val typed = search.trim()
                    // A server may offer voices it does not list.
                    if (typed.isNotEmpty() && usable.none { it.id == typed }) {
                        item {
                            TextButton(
                                onClick = {
                                    onPick(VoiceInfo(typed, "", "", emptyList()))
                                    onClose()
                                },
                                modifier = Modifier.padding(horizontal = 12.dp),
                            ) { Text("Use the voice ID “$typed”") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceRow(voice: VoiceInfo, isChosen: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 64.dp)
        .selectable(isChosen, role = Role.RadioButton, onClick = onClick)
        .padding(horizontal = 24.dp, vertical = 8.dp),
    Arrangement.spacedBy(14.dp),
    Alignment.CenterVertically,
) {
    VoiceAvatar(voice.name, 40.dp)
    Column(Modifier.weight(1f)) {
        Text(voice.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        val language = languageOf(voice)
        if (language.isNotEmpty()) {
            Text(language, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (isChosen) Icon(Icons.Check, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
}

private fun languageOf(voice: VoiceInfo) =
    if (voice.locale.isEmpty()) "" else Locale.forLanguageTag(voice.locale).displayName
