package io.github.nomadcxx.readify.playback

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Sends notification, lock screen and headset commands through the engine, like the app's own buttons. */
@OptIn(UnstableApi::class)
internal class SessionPlayer(private val engine: PlaybackEngine, player: Player) : ForwardingSimpleBasePlayer(player) {
    override fun getState(): State {
        val state = super.getState()
        val commands = Player.Commands.Builder()
        for (command in COMMANDS) if (state.availableCommands.contains(command)) commands.add(command)
        // Always there, so that they do not come and go at the ends of the document.
        commands.addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS)
        return state.buildUpon().setAvailableCommands(commands.build()).build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) = done { if (playWhenReady) engine.play() else engine.pause() }

    /** [PlaybackEngine.play] prepares the player itself. */
    override fun handlePrepare() = done { }

    override fun handleStop() = done { engine.stop() }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters) =
        done { engine.setSpeed(playbackParameters.speed) }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) = done {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT -> engine.next()
            Player.COMMAND_SEEK_TO_PREVIOUS -> engine.previous()
        }
    }

    private inline fun done(action: () -> Unit): ListenableFuture<*> {
        action()
        return Futures.immediateVoidFuture()
    }

    private companion object {
        /** No scrubbing: a passage's length is not the document's, and moving further can cost money. */
        val COMMANDS = intArrayOf(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            Player.COMMAND_RELEASE,
        )
    }
}
