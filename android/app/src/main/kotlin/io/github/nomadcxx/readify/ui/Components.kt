package io.github.nomadcxx.readify.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import io.github.nomadcxx.readify.data.VoiceSettings
import io.github.nomadcxx.readify.model.ProviderId
import java.text.NumberFormat
import kotlin.math.ceil

@Composable
fun ActionIcon(icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick, modifier.size(48.dp), enabled) { Icon(icon, label, Modifier.size(22.dp)) }

/** Short messages, with Undo after removing something. */
@Composable
fun Notices(model: ReadifyViewModel, modifier: Modifier = Modifier) {
    val ui by model.ui.collectAsState()
    val host = remember { SnackbarHostState() }
    LaunchedEffect(ui.notice) {
        val notice = ui.notice ?: return@LaunchedEffect
        val action = if (notice.removedId != null) "Undo" else null
        val duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short
        val answer = host.showSnackbar(notice.text, action, duration = duration)
        model.close(notice, isUndone = answer == SnackbarResult.ActionPerformed)
    }
    SnackbarHost(host, modifier) { Snackbar(it, shape = MaterialTheme.shapes.small) }
}

@Composable
fun MainButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    Button(onClick, modifier.heightIn(min = 56.dp), enabled, shape = MaterialTheme.shapes.medium, content = content)

@Composable
fun VoiceAvatar(name: String, size: Dp = 44.dp) = Box(
    Modifier.size(size).clip(CircleShape).background(voiceGradient(name)).clearAndSetSemantics { },
    Alignment.Center,
) {
    // The size is fixed, so the letters must not grow with the phone's font size.
    val text = with(LocalDensity.current) { (size * 0.34f).toSp() }
    Text(name.filter(Char::isLetterOrDigit).take(2).uppercase(), color = Color.White, fontSize = text, fontWeight = FontWeight.Bold, letterSpacing = 0.sp)
}

@Composable
fun ReadingProgress(fraction: Float, modifier: Modifier = Modifier) {
    val shown by animateFloatAsState(fraction, label = "progress")
    Box(
        Modifier.height(4.dp).then(modifier).fillMaxWidth().clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clearAndSetSemantics { }, // The passage number beside it says the same.
    ) {
        Box(Modifier.fillMaxWidth(shown.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(BrandGradient))
    }
}

fun format(number: Int): String = NumberFormat.getIntegerInstance().format(number)

/** Playback works without it. Only the notification needs it, so the answer doesn't matter here. */
@Composable
fun rememberNotificationRequest(): () -> Unit {
    val launcher = rememberLauncherForActivityResult(RequestPermission()) { }
    return { if (Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
}

/** What people call a site: its address without `www`. */
fun siteOf(url: String): String = url.toUri().host.orEmpty().removePrefix("www.")

/** At 900 characters a minute, as in the extension. */
fun listeningTime(chars: Int, speed: Float): String {
    val minutes = ceil(chars / (900 * speed)).toInt().coerceAtLeast(1)
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}

fun speedLabel(speed: Float) = "%.2f".format(speed).trimEnd('0').trimEnd('.', ',') + "×"

/** What to call the chosen voice: `harper_32` is Harper. */
fun VoiceSettings.label(provider: ProviderId) = when {
    name.isNotBlank() -> name
    voiceId.isBlank() -> if (provider == ProviderId.DEVICE) "Phone's default" else "No voice chosen"
    else -> voiceId.substringBeforeLast('_').replaceFirstChar(Char::uppercase)
}

val ProviderId.displayName
    get() = when (this) {
        ProviderId.SPEECHIFY -> "Speechify"
        ProviderId.OPENAI_COMPAT -> "OpenAI-compatible server"
        ProviderId.DEVICE -> "Phone voice"
    }
