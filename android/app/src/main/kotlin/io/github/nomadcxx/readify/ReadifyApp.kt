package io.github.nomadcxx.readify

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import io.github.nomadcxx.readify.data.DocumentStore
import io.github.nomadcxx.readify.data.FileAudioCache
import io.github.nomadcxx.readify.data.KeystoreSecretStore
import io.github.nomadcxx.readify.data.ReadifyDatabase
import io.github.nomadcxx.readify.data.RoomDocumentStore
import io.github.nomadcxx.readify.data.SecretStore
import io.github.nomadcxx.readify.data.SettingsStore
import io.github.nomadcxx.readify.playback.PlaybackEngine
import io.github.nomadcxx.readify.playback.PlaybackService
import java.io.File

/** Holds the one copy of everything the screens and the playback service share. */
class ReadifyApp : Application() {
    private val database by lazy { ReadifyDatabase.open(this) }

    val documents: DocumentStore by lazy { RoomDocumentStore(database) }
    val audioCache by lazy { FileAudioCache(database, File(cacheDir, "audio")) }
    val secrets: SecretStore by lazy { KeystoreSecretStore(this) }
    val settings by lazy { SettingsStore(this) }

    val engine by lazy {
        PlaybackEngine(
            context = this,
            documents = documents,
            cache = audioCache,
            startService = { startService(Intent(this, PlaybackService::class.java)) },
            isOnline = { getSystemService(ConnectivityManager::class.java).activeNetwork != null },
        )
    }
}
