package io.github.nomadcxx.readify.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import io.github.nomadcxx.readify.ReadifyApp

/** Keeps playback alive without a screen. Media3 shows the notification and handles the foreground state. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private lateinit var session: MediaSession
    private val engine get() = (application as ReadifyApp).engine

    override fun onCreate() {
        super.onCreate()
        val builder = MediaSession.Builder(this, engine.sessionPlayer)
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            builder.setSessionActivity(
                PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE),
            )
        }
        session = builder.build()
        setListener(object : Listener {
            override fun onForegroundServiceStartNotAllowedException() = engine.backgroundStartRefused()
        })
        addSession(session)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    /** The app was swiped away. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (isPlaybackOngoing) return
        engine.stop()
        stopSelf()
    }

    override fun onDestroy() {
        session.release()
        super.onDestroy()
    }
}
