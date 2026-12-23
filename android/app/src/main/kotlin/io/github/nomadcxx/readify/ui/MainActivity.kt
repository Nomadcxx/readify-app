package io.github.nomadcxx.readify.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier

class MainActivity : ComponentActivity() {
    private val model: ReadifyViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) receive(intent)
        setContent {
            ReadifyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.safeDrawingPadding()) { ReadifyScreens(model) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    /** Text or a link shared from another app, or text selected in one. */
    private fun receive(intent: Intent) {
        // Reopening the app from the recent apps list repeats the last intent.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val extra = when (intent.action) {
            Intent.ACTION_SEND -> Intent.EXTRA_TEXT
            Intent.ACTION_PROCESS_TEXT -> Intent.EXTRA_PROCESS_TEXT
            else -> return
        }
        model.share(intent.getCharSequenceExtra(extra)?.toString().orEmpty())
    }
}

@Composable
private fun ReadifyScreens(model: ReadifyViewModel) {
    val ui by model.ui.collectAsState()
    val home = if (ui.open != null) Screen.READER else Screen.PASTE
    BackHandler(enabled = ui.screen != home) { model.show(home) }
    when (ui.screen) {
        Screen.PASTE -> PasteScreen(model)
        Screen.STARTING -> Unit
        Screen.READER -> ReaderScreen(model)
        Screen.BROWSER -> BrowserScreen(model, onClose = { model.show(ui.beforePage) })
        Screen.SETTINGS -> SettingsScreen(model, onClose = { model.show(home) })
    }
}
