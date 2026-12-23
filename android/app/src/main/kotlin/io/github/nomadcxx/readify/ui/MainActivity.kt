package io.github.nomadcxx.readify.ui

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
        setContent {
            ReadifyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.safeDrawingPadding()) { ReadifyScreens(model) }
                }
            }
        }
    }
}

@Composable
private fun ReadifyScreens(model: ReadifyViewModel) {
    val ui by model.ui.collectAsState()
    val home = if (ui.open != null) Screen.READER else Screen.PASTE
    BackHandler(enabled = ui.screen != home) { model.show(home) }
    when (ui.screen) {
        Screen.PASTE -> PasteScreen(model)
        Screen.READER -> ReaderScreen(model)
        Screen.SETTINGS -> SettingsScreen(model, onClose = { model.show(home) })
    }
}
