package com.hina.player.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.hina.player.HinaApplication
import com.hina.player.data.HinaStorage
import com.hina.player.player.PlayerActivity
import java.io.File

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private lateinit var player: ExoPlayer
    private var mediaSession: MediaSession? = null
    private lateinit var storage: HinaStorage

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastTrackedPath: String? = null
    private var lastTrackedPositionMs: Long = 0L
    private var lastTrackedDurationMs: Long = 0L

    private val periodicSaveRunnable = object : Runnable {
        override fun run() {
            saveCurrentPlaybackPosition()
            if (::player.isInitialized && player.isPlaying) {
                mainHandler.postDelayed(this, SAVE_INTERVAL_MS)
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Persist previous track's last position before updating tracked item
            persistLastTrackedPosition()

            val newPath = mediaItem?.mediaId?.takeIf { it.isNotBlank() }
            lastTrackedPath = newPath
            lastTrackedPositionMs = 0L
            lastTrackedDurationMs = 0L

            if (newPath != null) {
                val folderPath = mediaItem.mediaMetadata.extras
                    ?.getString(MediaItemFactory.EXTRA_FOLDER_PATH)
                    ?: File(newPath).parent.orEmpty()
                storage.setLastPlayed(newPath, folderPath)

                // When user taps Prev/Next or auto-advances to another video, restore its saved position
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                ) {
                    val saved = storage.getPosition(newPath)
                    if (saved != null && saved.positionMs > RESUME_MIN_MS) {
                        val currentPos = player.currentPosition
                        if (currentPos < 1_500L) {
                            player.seekTo(saved.positionMs)
                        }
                    }
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mainHandler.removeCallbacks(periodicSaveRunnable)
            if (isPlaying) {
                mainHandler.postDelayed(periodicSaveRunnable, SAVE_INTERVAL_MS)
            } else {
                saveCurrentPlaybackPosition()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> {
                    updateTrackedSnapshot()
                }
                Player.STATE_ENDED -> {
                    val currentPath = player.currentMediaItem?.mediaId
                    if (!currentPath.isNullOrBlank()) {
                        val dur = player.duration.coerceAtLeast(0L)
                        storage.savePosition(currentPath, 0L, dur)
                        lastTrackedPositionMs = 0L
                    }
                }
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                saveCurrentPlaybackPosition()
            }
        }
    }

    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                .buildUpon()
                .add(SessionCommand(CMD_STOP_PLAYBACK, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == CMD_STOP_PLAYBACK) {
                stopPlaybackAndService()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }
    }

    override fun onCreate() {
        super.onCreate()
        storage = (application as HinaApplication).storage

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        player = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(SEEK_INCREMENT_MS)
            .setSeekForwardIncrementMs(SEEK_INCREMENT_MS)
            .build()

        player.addListener(playerListener)

        val sessionActivityIntent = Intent(this, PlayerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            sessionActivityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        mediaSession = MediaSession.Builder(this, player)
            .setCallback(sessionCallback)
            .setSessionActivity(sessionActivityPendingIntent)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep audio playing in background when user swipes away recents if actively playing;
        // stop cleanly if paused or idle.
        if (!::player.isInitialized || !player.playWhenReady || player.mediaItemCount == 0) {
            stopPlaybackAndService()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(periodicSaveRunnable)
        saveCurrentPlaybackPosition()
        mediaSession?.run {
            player.removeListener(playerListener)
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    private fun stopPlaybackAndService() {
        mainHandler.removeCallbacks(periodicSaveRunnable)
        saveCurrentPlaybackPosition()
        if (::player.isInitialized) {
            player.pause()
            player.stop()
            player.clearMediaItems()
        }
        lastTrackedPath = null
        lastTrackedPositionMs = 0L
        lastTrackedDurationMs = 0L
        stopSelf()
    }

    private fun updateTrackedSnapshot() {
        if (!::player.isInitialized) return
        val path = player.currentMediaItem?.mediaId ?: return
        val pos = player.currentPosition.coerceAtLeast(0L)
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: lastTrackedDurationMs
        lastTrackedPath = path
        lastTrackedPositionMs = pos
        lastTrackedDurationMs = dur
    }

    private fun saveCurrentPlaybackPosition() {
        if (!::player.isInitialized) return
        val currentItem = player.currentMediaItem
        val path = currentItem?.mediaId
        if (!path.isNullOrBlank()) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            lastTrackedPath = path
            lastTrackedPositionMs = pos
            if (dur > 0L) lastTrackedDurationMs = dur
            storage.savePosition(path, pos, lastTrackedDurationMs)
        } else {
            persistLastTrackedPosition()
        }
    }

    private fun persistLastTrackedPosition() {
        val path = lastTrackedPath ?: return
        if (lastTrackedPositionMs > 0L || lastTrackedDurationMs > 0L) {
            storage.savePosition(path, lastTrackedPositionMs, lastTrackedDurationMs)
        }
    }

    companion object {
        const val CMD_STOP_PLAYBACK = "com.hina.player.CMD_STOP_PLAYBACK"
        private const val SAVE_INTERVAL_MS = 3_000L
        private const val SEEK_INCREMENT_MS = 10_000L
        private const val RESUME_MIN_MS = 1_500L
    }
}
