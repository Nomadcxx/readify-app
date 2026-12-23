package io.github.nomadcxx.readify.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.web.BrowserHost
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(model: ReadifyViewModel, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var provider by remember { mutableStateOf(model.settings.value.activeProvider) }
    // Not saved with the screen's state, because it is secret.
    val key = remember(provider) { TextFieldState() }
    var form by remember(provider) { mutableStateOf(model.formFor(provider)) }
    var hasKey by remember(provider) { mutableStateOf(false) }
    var message by remember(provider) { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    LaunchedEffect(provider) { hasKey = model.hasKey(provider) }

    fun run(action: suspend () -> String) {
        isBusy = true
        message = null
        scope.launch {
            try {
                message = action()
            } finally {
                isBusy = false
            }
        }
    }

    suspend fun submit(action: suspend (SettingsForm) -> SettingsResult) =
        action(form.copy(key = key.text.toString())).also { if (it.saved) key.clearText() }

    // The save or test that needed the permission, to finish once it is granted.
    var waiting by remember { mutableStateOf<(suspend (SettingsForm) -> SettingsResult)?>(null) }
    val askForLocalNetwork = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        val action = waiting
        waiting = null
        if (granted && action != null) run { submit(action).message } else message = LOCAL_NETWORK_REFUSED
    }

    fun attempt(action: suspend (SettingsForm) -> SettingsResult) = run {
        val result = submit(action)
        hasKey = model.hasKey(provider)
        if (!result.needsLocalPermission) return@run result.message
        waiting = action
        askForLocalNetwork.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        "That address is on your home network, so Android asks if Readify may reach it."
    }

    var isChoosingVoice by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ActionIcon(Icons.Back, "Back", onClick = onClose)
            Text("Settings", Modifier.padding(start = 4.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            Arrangement.spacedBy(28.dp),
        ) {
            Section("Who reads to you") {
                Card { ProviderId.entries.forEach { ProviderRow(it, it == provider) { provider = it } } }
            }
            if (provider != ProviderId.DEVICE) {
                Section("Connection") {
                    if (provider == ProviderId.OPENAI_COMPAT) {
                        Field("Server address", form.address, KeyboardType.Uri) { form = form.copy(address = it) }
                    }
                    OutlinedSecureTextField(
                        state = key,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("API key") },
                        shape = MaterialTheme.shapes.small,
                        supportingText = {
                            Text(if (hasKey) "A key is saved. Leave this empty to keep it." else "No key is saved.")
                        },
                    )
                    Field("Model", form.model) { form = form.copy(model = it) }
                }
            }
            Section("Voice") {
                Card {
                    Row(
                        Modifier.fillMaxWidth().clickable(onClickLabel = "change voice") { isChoosingVoice = true }.padding(16.dp),
                        Arrangement.spacedBy(14.dp),
                        Alignment.CenterVertically,
                    ) {
                        val name = form.voice.label(provider)
                        VoiceAvatar(name, 40.dp)
                        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Icon(Icons.Expand, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MainButton(onClick = { attempt(model::save) }, Modifier.weight(1f), !isBusy) { Text("Save") }
                    OutlinedButton(
                        onClick = { attempt(model::test) },
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                        enabled = !isBusy,
                        shape = MaterialTheme.shapes.medium,
                    ) { Text("Test") }
                }
                if (hasKey) {
                    TextButton(
                        onClick = {
                            run {
                                model.removeKey(provider)
                                hasKey = false
                                "Key removed."
                            }
                        },
                        enabled = !isBusy,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("Remove key") }
                }
            }
            Section("Websites") {
                val settings by model.settings.collectAsState()
                Card {
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(settings.blockAds, role = Role.Switch, onValueChange = model::setBlockAds)
                            .padding(16.dp),
                        Arrangement.spacedBy(14.dp),
                        Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Block ads", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Pages load with less clutter. Substack and sign-in pages are left as they are.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(settings.blockAds, onCheckedChange = null)
                    }
                }
                Text(
                    "Sign in once to hear posts you subscribe to. You sign in on the site's own page, and Readify never sees your password.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { model.openPage(SUBSTACK_SIGN_IN) }) { Text("Sign in to Substack") }
                    TextButton(
                        onClick = {
                            BrowserHost.forgetSites()
                            message = "Signed out of every website."
                        },
                    ) { Text("Sign out of all") }
                }
            }
            Section("Saved audio") {
                Text(
                    "Passages you've heard are kept on this phone, up to 150 MB, so hearing them again costs nothing.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(
                    onClick = {
                        run {
                            model.clearAudio()
                            "Saved audio cleared."
                        }
                    },
                    enabled = !isBusy,
                ) { Text("Clear audio cache") }
            }
        }
    }

    if (isChoosingVoice) {
        VoiceSheet(
            title = "${provider.displayName} voices",
            model = form.model.trim(),
            chosen = form.voice.voiceId,
            load = { model.voices(form.copy(key = key.text.toString())) },
            onPick = { form = form.copy(voice = it.toSettings(provider, form.model)) },
            onClose = { isChoosingVoice = false },
        )
    }
}

private const val SUBSTACK_SIGN_IN = "https://substack.com/sign-in"

@Composable
private fun Section(title: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    content()
}

@Composable
private fun Card(content: @Composable () -> Unit) = Surface(
    shape = MaterialTheme.shapes.medium,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
) { Column { content() } }

@Composable
private fun ProviderRow(provider: ProviderId, isChosen: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(isChosen, role = Role.RadioButton, onClick = onClick).padding(16.dp),
    Arrangement.spacedBy(14.dp),
    Alignment.CenterVertically,
) {
    RadioButton(
        selected = isChosen,
        onClick = null,
        colors = RadioButtonDefaults.colors(selectedColor = MaterialTheme.colorScheme.onPrimaryContainer),
    )
    Column {
        Text(provider.displayName, style = MaterialTheme.typography.titleMedium)
        Text(
            when (provider) {
                ProviderId.SPEECHIFY -> "Highlights each word as it's read. Needs your API key."
                ProviderId.OPENAI_COMPAT -> "OpenAI itself, or a server you run at home."
                ProviderId.DEVICE -> "Free, and works offline."
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun Field(label: String, value: String, keyboard: KeyboardType = KeyboardType.Ascii, onChange: (String) -> Unit) =
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        shape = MaterialTheme.shapes.small,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboard),
        singleLine = true,
    )
