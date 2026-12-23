package io.github.nomadcxx.readify.ui

import android.content.Intent
import android.net.Uri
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
import androidx.core.content.IntentCompat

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

    /** Text, a link or a PDF shared from another app, a PDF opened with Readify, or text selected in another app. */
    private fun receive(intent: Intent) {
        // Reopening the app from the recent apps list repeats the last intent.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val pdf = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (pdf != null) return model.openPdf(pdf)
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
    BackHandler(enabled = ui.screen != Screen.HOME) { model.show(Screen.HOME) }
    when (ui.screen) {
        Screen.HOME -> HomeScreen(model)
        Screen.PASTE -> PasteScreen(model)
        Screen.STARTING -> Unit
        Screen.READER -> ReaderScreen(model)
        Screen.BROWSER -> BrowserScreen(model, onClose = { model.show(ui.beforePage) })
        Screen.SETTINGS -> {
            BackHandler { model.show(ui.beforeSettings) }
            SettingsScreen(model, onClose = { model.show(ui.beforeSettings) })
        }
    }
    ui.pdfProblem?.let { PdfProblem(it, model::closePdfProblem) }
    ui.costWarningChars?.let { CostWarning(it, model::answerCostWarning) }
}
