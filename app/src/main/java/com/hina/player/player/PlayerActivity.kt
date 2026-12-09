package com.hina.player.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.media3.ui.CaptionStyleCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.common.util.concurrent.ListenableFuture
import com.hina.player.HinaApplication
import com.hina.player.R
import com.hina.player.data.HinaStorage
import com.hina.player.databinding.ActivityPlayerBinding
import com.hina.player.files.VideoFileScanner
import com.hina.player.playback.MediaItemFactory
import com.hina.player.playback.PlaybackService
import com.hina.player.subtitle.SubtitleUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var storage: HinaStorage

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var gestureController: PlayerGestureController? = null

    private var pendingPlaylistPaths: ArrayList<String>? = null
    private var pendingStartIndex: Int = 0
    private var hasLoadedPendingPlaylist = false
    private var isUserClosing = false

    private var isControlsVisible = false
    private var isSeekBarTracking = false

    private val uiHandler = Handler(Looper.getMainLooper())

    private val autoHideControlsRunnable = Runnable {
        if (isControlsVisible && !isSeekBarTracking && mediaController?.isPlaying == true) {
            setControlsVisible(false)
        }
    }

    private val progressUpdaterRunnable = object : Runnable {
        override fun run() {
            updateProgressUi()
            if (mediaController != null) {
                uiHandler.postDelayed(this, PROGRESS_UPDATE_MS)
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePlayPauseIcon(isPlaying)
            updateKeepScreenOn(isPlaying)
            if (isPlaying && isControlsVisible) {
                scheduleAutoHideControls()
            } else {
                uiHandler.removeCallbacks(autoHideControlsRunnable)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            updateProgressUi()
            updateNavigationButtons()
            if (playbackState == Player.STATE_READY) {
                updateHeaderInfo()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateHeaderInfo()
            updateNavigationButtons()
            updateProgressUi()
        }

        override fun onTracksChanged(tracks: Tracks) {
            updateSubtitleButtonState(tracks)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        storage = (application as HinaApplication).storage

        configureImmersiveMode()
        configureSubtitleStyling()
        setupControls()
        setupGestures()
        configureDisplayCutoutInsets()
        setupBackHandler()

        extractIntentPlaylist(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIntentPlaylist(intent)
        val controller = mediaController
        if (controller != null && !hasLoadedPendingPlaylist && pendingPlaylistPaths != null) {
            loadPendingPlaylist(controller)
        }
    }

    override fun onStart() {
        super.onStart()
        initializeMediaController()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
        }
    }

    override fun onStop() {
        uiHandler.removeCallbacks(progressUpdaterRunnable)
        uiHandler.removeCallbacks(autoHideControlsRunnable)

        // Detach video surface while keeping audio playing in PlaybackService (Req #11)
        binding.playerView.player = null

        val controller = mediaController
        if (controller != null) {
            saveCurrentPosition(controller)
            controller.removeListener(playerListener)
        }
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        mediaController = null

        super.onStop()
    }

    // --- Setup ---

    private fun extractIntentPlaylist(intent: Intent?) {
        val paths = intent?.getStringArrayListExtra(EXTRA_PLAYLIST_PATHS)
        if (!paths.isNullOrEmpty()) {
            pendingPlaylistPaths = paths
            pendingStartIndex = intent.getIntExtra(EXTRA_START_INDEX, 0)
                .coerceIn(0, paths.lastIndex)
            hasLoadedPendingPlaylist = false
        }
    }

    private fun configureImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()
    }

    private fun hideSystemBars() {
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        // Use BEHAVIOR_DEFAULT so system swipe-back triggers immediately on the first swipe
        // instead of consuming the first swipe just to reveal transient system bars.
        insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun configureDisplayCutoutInsets() {
        val baseTopStart = dpToPx(18)
        val baseTop = dpToPx(14)
        val baseTopEnd = dpToPx(18)
        val baseTopBottom = dpToPx(22)

        val baseBottomH = dpToPx(20)
        val baseBottomTop = dpToPx(18)
        val baseBottom = dpToPx(16)

        ViewCompat.setOnApplyWindowInsetsListener(binding.controlsOverlay) { _, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val sysGestures = insets.getInsets(WindowInsetsCompat.Type.systemGestures())
            gestureController?.updateSystemGestureInsets(sysGestures.left, sysGestures.right)
            binding.topBar.setPadding(
                baseTopStart + cutout.left,
                baseTop + cutout.top,
                baseTopEnd + cutout.right,
                baseTopBottom,
            )
            binding.bottomMenu.setPadding(
                baseBottomH + cutout.left,
                baseBottomTop,
                baseBottomH + cutout.right,
                baseBottom + cutout.bottom,
            )
            insets
        }
    }

    private fun configureSubtitleStyling() {
        binding.playerView.subtitleView?.apply {
            setStyle(
                CaptionStyleCompat(
                    Color.WHITE,
                    Color.parseColor("#66000000"),
                    Color.TRANSPARENT,
                    CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                    Color.BLACK,
                    null,
                )
            )
            setApplyEmbeddedStyles(true)
            setApplyEmbeddedFontSizes(true)
            setBottomPaddingFraction(0.08f)
        }
    }

    private fun setupControls() {
        // Large top-left X close button (Req #10)
        binding.btnClosePlayer.setOnClickListener {
            stopPlaybackAndExit()
        }

        // Subtitle track & external file picker (Req #5)
        binding.btnSubtitles.setOnClickListener {
            scheduleAutoHideControls()
            showSubtitleSelectorDialog()
        }

        // Previous video file (Req #9)
        binding.btnPrevFile.setOnClickListener {
            scheduleAutoHideControls()
            switchToAdjacentVideo(offset = -1)
        }

        // 10s backward (Req #9)
        binding.btnRew10.setOnClickListener {
            scheduleAutoHideControls()
            seekRelative(-SEEK_STEP_MS)
        }

        // Play / Pause (Req #9)
        binding.btnPlayPause.setOnClickListener {
            togglePlayPause(showCenterFeedback = false)
            scheduleAutoHideControls()
        }

        // 10s forward (Req #9)
        binding.btnFwd10.setOnClickListener {
            scheduleAutoHideControls()
            seekRelative(SEEK_STEP_MS)
        }

        // Next video file (Req #9)
        binding.btnNextFile.setOnClickListener {
            scheduleAutoHideControls()
            switchToAdjacentVideo(offset = +1)
        }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val dur = mediaController?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: return
                val targetMs = (dur * progress) / SEEKBAR_MAX
                binding.tvCurrentTime.text = VideoFileScanner.formatDuration(targetMs)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isSeekBarTracking = true
                uiHandler.removeCallbacks(autoHideControlsRunnable)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isSeekBarTracking = false
                val controller = mediaController ?: return
                val dur = controller.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: return
                val progress = seekBar?.progress ?: 0
                val targetMs = (dur * progress) / SEEKBAR_MAX
                controller.seekTo(targetMs)
                saveCurrentPosition(controller)
                scheduleAutoHideControls()
            }
        })
    }

    private fun setupGestures() {
        val controller = PlayerGestureController(
            context = this,
            onSingleTap = {
                setControlsVisible(!isControlsVisible)
            },
            onDoubleTap = {
                togglePlayPause(showCenterFeedback = true)
            },
            getCurrentPositionMs = {
                mediaController?.currentPosition?.coerceAtLeast(0L) ?: 0L
            },
            getDurationMs = {
                mediaController?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            },
            onSeekDragStart = {
                uiHandler.removeCallbacks(autoHideControlsRunnable)
                binding.seekHud.visibility = View.VISIBLE
            },
            onSeekDragUpdate = { targetMs, deltaMs, durationMs ->
                binding.tvSeekDelta.text = VideoFileScanner.formatSignedDelta(deltaMs)
                binding.tvSeekTarget.text =
                    "${VideoFileScanner.formatDuration(targetMs)} / ${VideoFileScanner.formatDuration(durationMs)}"
                if (isControlsVisible && durationMs > 0L) {
                    binding.tvCurrentTime.text = VideoFileScanner.formatDuration(targetMs)
                    binding.seekBar.progress = ((targetMs * SEEKBAR_MAX) / durationMs).toInt()
                }
            },
            onSeekDragEnd = { targetMs ->
                binding.seekHud.visibility = View.GONE
                val controller = mediaController ?: return@PlayerGestureController
                controller.seekTo(targetMs)
                saveCurrentPosition(controller)
                updateProgressUi()
                if (isControlsVisible) {
                    scheduleAutoHideControls()
                }
            },
            onSeekDragCancel = {
                binding.seekHud.visibility = View.GONE
                updateProgressUi()
                if (isControlsVisible) {
                    scheduleAutoHideControls()
                }
            },
        )
        gestureController = controller
        binding.gestureSurface.setOnTouchListener(controller)
    }

    private fun setupBackHandler() {
        // Back button stops playback and returns to file browser (Req #12)
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    stopPlaybackAndExit()
                }
            }
        )
    }

    // --- MediaController Connection ---

    private fun initializeMediaController() {
        val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                if (isFinishing || isDestroyed) return@addListener
                try {
                    val controller = future.get()
                    onControllerReady(controller)
                } catch (_: Exception) {
                    Toast.makeText(this, "재생 서비스를 시작하지 못했습니다.", Toast.LENGTH_SHORT).show()
                    finish()
                }
            },
            ContextCompat.getMainExecutor(this),
        )
    }

    private fun onControllerReady(controller: MediaController) {
        mediaController = controller
        binding.playerView.player = controller
        controller.addListener(playerListener)

        if (!hasLoadedPendingPlaylist && pendingPlaylistPaths != null) {
            loadPendingPlaylist(controller)
        } else {
            // Returning from background / notification -> seamlessly resume live UI
            updateHeaderInfo()
            updatePlayPauseIcon(controller.isPlaying)
            updateKeepScreenOn(controller.isPlaying)
            updateNavigationButtons()
            updateProgressUi()
            updateSubtitleButtonState(controller.currentTracks)
            if (isControlsVisible && controller.isPlaying) {
                scheduleAutoHideControls()
            }
        }

        uiHandler.removeCallbacks(progressUpdaterRunnable)
        uiHandler.post(progressUpdaterRunnable)
    }

    private fun loadPendingPlaylist(controller: MediaController) {
        val paths = pendingPlaylistPaths ?: return
        val startIndex = pendingStartIndex.coerceIn(0, paths.lastIndex)
        hasLoadedPendingPlaylist = true

        val targetPath = paths[startIndex]
        val currentPlayingPath = controller.currentMediaItem?.mediaId

        // If user re-opened the exact same file that is already playing in background, keep playing seamlessly
        if (currentPlayingPath != null &&
            currentPlayingPath == targetPath &&
            controller.mediaItemCount == paths.size &&
            controller.playbackState != Player.STATE_IDLE &&
            controller.playbackState != Player.STATE_ENDED
        ) {
            if (!controller.isPlaying) {
                controller.play()
            }
            updateHeaderInfo()
            updatePlayPauseIcon(controller.isPlaying)
            updateKeepScreenOn(controller.isPlaying)
            updateNavigationButtons()
            updateProgressUi()
            scheduleAutoHideControls()
            return
        }

        // Build MediaItems (with auto-detected & UTF-8/SMI-converted external subtitles) off the main thread
        lifecycleScope.launch {
            val built = withContext(Dispatchers.IO) {
                val items = paths.mapNotNull { path ->
                    val file = File(path)
                    if (file.exists()) {
                        MediaItemFactory.createMediaItem(this@PlayerActivity, file)
                    } else {
                        null
                    }
                }
                val resolvedIndex = items.indexOfFirst { it.mediaId == targetPath }
                    .takeIf { it >= 0 } ?: 0
                val savedPos = storage.getPosition(targetPath)?.positionMs ?: 0L
                Triple(items, resolvedIndex, savedPos)
            }

            if (isFinishing || isDestroyed || isUserClosing) return@launch
            val activeController = mediaController ?: return@launch
            val (items, resolvedIndex, savedPos) = built
            if (items.isEmpty()) {
                Toast.makeText(this@PlayerActivity, "재생할 동영상 파일을 찾을 수 없습니다.", Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }

            // Ensure text tracks are enabled by default when subtitles exist
            activeController.trackSelectionParameters = activeController.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()

            activeController.setMediaItems(items, resolvedIndex, savedPos)
            activeController.prepare()
            activeController.play()

            val currentFile = File(items[resolvedIndex].mediaId)
            storage.setLastPlayed(
                filePath = items[resolvedIndex].mediaId,
                folderPath = currentFile.parent.orEmpty(),
            )

            updateHeaderInfo()
            updatePlayPauseIcon(true)
            updateKeepScreenOn(true)
            updateNavigationButtons()
            updateProgressUi()
            scheduleAutoHideControls()
        }
    }

    // --- Playback Actions ---

    private fun togglePlayPause(showCenterFeedback: Boolean) {
        val controller = mediaController ?: return
        if (controller.isPlaying) {
            controller.pause()
            saveCurrentPosition(controller)
            if (showCenterFeedback) showPlayPauseFeedback(isNowPlaying = false)
        } else {
            if (controller.playbackState == Player.STATE_ENDED) {
                controller.seekTo(0L)
            }
            controller.play()
            if (showCenterFeedback) showPlayPauseFeedback(isNowPlaying = true)
        }
    }

    private fun seekRelative(deltaMs: Long) {
        val controller = mediaController ?: return
        val dur = controller.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: Long.MAX_VALUE
        val newPos = (controller.currentPosition + deltaMs).coerceIn(0L, dur)
        controller.seekTo(newPos)
        saveCurrentPosition(controller)
        updateProgressUi()
    }

    private fun switchToAdjacentVideo(offset: Int) {
        val controller = mediaController ?: return
        val count = controller.mediaItemCount
        if (count <= 0) return

        val targetIndex = controller.currentMediaItemIndex + offset
        if (targetIndex < 0) {
            Toast.makeText(this, R.string.no_previous_video, Toast.LENGTH_SHORT).show()
            return
        }
        if (targetIndex >= count) {
            Toast.makeText(this, R.string.no_next_video, Toast.LENGTH_SHORT).show()
            return
        }

        // Save position of current file first, then jump directly to target file's saved position (Req #7)
        saveCurrentPosition(controller)
        val targetItem = controller.getMediaItemAt(targetIndex)
        val savedPos = storage.getPosition(targetItem.mediaId)?.positionMs ?: 0L
        controller.seekTo(targetIndex, savedPos)
        controller.play()
        updateHeaderInfo()
        updateNavigationButtons()
        updateProgressUi()
    }

    private fun stopPlaybackAndExit() {
        if (isUserClosing) return
        isUserClosing = true

        val controller = mediaController
        if (controller != null) {
            saveCurrentPosition(controller)
            controller.sendCustomCommand(
                SessionCommand(PlaybackService.CMD_STOP_PLAYBACK, Bundle.EMPTY),
                Bundle.EMPTY,
            )
            controller.pause()
            controller.stop()
            controller.clearMediaItems()
        }
        finish()
    }

    private fun saveCurrentPosition(controller: MediaController) {
        val path = controller.currentMediaItem?.mediaId ?: return
        if (path.isBlank()) return
        val pos = controller.currentPosition.coerceAtLeast(0L)
        val dur = controller.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        storage.savePosition(path, pos, dur)
    }

    // --- Subtitle Selector Dialog (Req #5) ---

    private fun showSubtitleSelectorDialog() {
        val controller = mediaController ?: return
        val currentItem = controller.currentMediaItem ?: return
        val currentVideoFile = File(currentItem.mediaId)

        val tracks = controller.currentTracks
        val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        val isTextDisabled = controller.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)

        data class SubOption(
            val label: String,
            val isSelected: Boolean,
            val onSelect: () -> Unit,
        )

        val options = mutableListOf<SubOption>()

        // Option 0: Turn subtitles off
        options.add(
            SubOption(
                label = getString(R.string.subtitle_off),
                isSelected = isTextDisabled || textGroups.none { it.isSelected },
                onSelect = {
                    controller.trackSelectionParameters = controller.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                },
            )
        )

        // Loaded embedded & auto-attached external subtitle tracks
        val attachedSubtitleIds = mutableSetOf<String>()
        textGroups.forEachIndexed { groupIdx, group ->
            for (trackIdx in 0 until group.length) {
                if (!group.isTrackSupported(trackIdx)) continue
                val format = group.getTrackFormat(trackIdx)
                format.id?.let { attachedSubtitleIds.add(it) }
                val label = format.label
                    ?: format.language?.let { "자막 ($it)" }
                    ?: "자막 트랙 ${groupIdx + 1}"
                val selected = !isTextDisabled && group.isTrackSelected(trackIdx)
                options.add(
                    SubOption(
                        label = label,
                        isSelected = selected,
                        onSelect = {
                            controller.trackSelectionParameters = controller.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(
                                    TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIdx))
                                )
                                .build()
                        },
                    )
                )
            }
        }

        // Additional external subtitle files in the same folder not yet attached
        val folderSubtitles = SubtitleUtils.findAllSubtitlesInFolder(currentVideoFile)
        val extraSubtitles = folderSubtitles.filterNot { sub ->
            sub.absolutePath in attachedSubtitleIds ||
                VideoFileScanner.canonicalPathSafe(sub) in attachedSubtitleIds ||
                currentItem.localConfiguration?.subtitleConfigurations?.any { it.id == sub.absolutePath } == true
        }
        extraSubtitles.forEach { subFile ->
            options.add(
                SubOption(
                    label = "[파일] ${subFile.name}",
                    isSelected = false,
                    onSelect = {
                        attachExternalSubtitle(currentVideoFile, subFile)
                    },
                )
            )
        }

        if (options.size <= 1) {
            Toast.makeText(this, R.string.subtitle_none_available, Toast.LENGTH_SHORT).show()
            return
        }

        val labels = options.map { it.label }.toTypedArray()
        val checkedIndex = options.indexOfFirst { it.isSelected }.coerceAtLeast(0)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.subtitle_dialog_title)
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                options[which].onSelect()
                dialog.dismiss()
                hideSystemBars()
            }
            .setNegativeButton(R.string.cancel) { dialog, _ ->
                dialog.dismiss()
                hideSystemBars()
            }
            .setOnDismissListener {
                hideSystemBars()
            }
            .show()
    }

    private fun attachExternalSubtitle(videoFile: File, subtitleFile: File) {
        val controller = mediaController ?: return
        val currentIndex = controller.currentMediaItemIndex
        val resumePos = controller.currentPosition.coerceAtLeast(0L)
        val wasPlaying = controller.isPlaying

        lifecycleScope.launch {
            val updatedItem = withContext(Dispatchers.IO) {
                MediaItemFactory.createMediaItem(
                    context = this@PlayerActivity,
                    videoFile = videoFile,
                    extraSubtitleFile = subtitleFile,
                )
            }
            val activeController = mediaController ?: return@launch
            if (currentIndex in 0 until activeController.mediaItemCount) {
                activeController.trackSelectionParameters = activeController.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .build()
                activeController.replaceMediaItem(currentIndex, updatedItem)
                activeController.seekTo(currentIndex, resumePos)
                if (wasPlaying) activeController.play()
            }
        }
    }

    // --- UI Updates ---

    private fun setControlsVisible(visible: Boolean) {
        isControlsVisible = visible
        uiHandler.removeCallbacks(autoHideControlsRunnable)

        binding.controlsOverlay.animate().cancel()
        if (visible) {
            binding.controlsOverlay.visibility = View.VISIBLE
            binding.controlsOverlay.alpha = 0f
            binding.controlsOverlay.animate()
                .alpha(1f)
                .setDuration(160L)
                .start()
            updateProgressUi()
            if (mediaController?.isPlaying == true) {
                scheduleAutoHideControls()
            }
        } else {
            hideSystemBars()
            binding.controlsOverlay.animate()
                .alpha(0f)
                .setDuration(160L)
                .withEndAction {
                    if (!isControlsVisible) {
                        binding.controlsOverlay.visibility = View.GONE
                    }
                }
                .start()
        }
    }

    private fun scheduleAutoHideControls() {
        uiHandler.removeCallbacks(autoHideControlsRunnable)
        if (isControlsVisible && mediaController?.isPlaying == true) {
            uiHandler.postDelayed(autoHideControlsRunnable, AUTO_HIDE_DELAY_MS)
        }
    }

    private fun showPlayPauseFeedback(isNowPlaying: Boolean) {
        binding.ivPlayPauseFeedback.setImageResource(
            if (isNowPlaying) R.drawable.ic_play else R.drawable.ic_pause
        )
        binding.playPauseFeedback.animate().cancel()
        binding.playPauseFeedback.visibility = View.VISIBLE
        binding.playPauseFeedback.alpha = 1f
        binding.playPauseFeedback.scaleX = 0.85f
        binding.playPauseFeedback.scaleY = 0.85f
        binding.playPauseFeedback.animate()
            .scaleX(1.05f)
            .scaleY(1.05f)
            .setDuration(140L)
            .withEndAction {
                binding.playPauseFeedback.animate()
                    .alpha(0f)
                    .setStartDelay(220L)
                    .setDuration(240L)
                    .withEndAction {
                        binding.playPauseFeedback.visibility = View.GONE
                    }
                    .start()
            }
            .start()
    }

    private fun updateHeaderInfo() {
        val controller = mediaController ?: return
        val item = controller.currentMediaItem
        val title = item?.mediaMetadata?.title?.toString()
            ?: item?.mediaId?.let { File(it).name }
            ?: getString(R.string.app_name)
        binding.tvVideoTitle.text = title

        val count = controller.mediaItemCount
        if (count > 0) {
            binding.tvPlaylistIndex.text = "${controller.currentMediaItemIndex + 1} / $count"
            binding.tvPlaylistIndex.visibility = View.VISIBLE
        } else {
            binding.tvPlaylistIndex.visibility = View.GONE
        }
    }

    private fun updatePlayPauseIcon(isPlaying: Boolean) {
        binding.btnPlayPause.setImageResource(
            if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    private fun updateNavigationButtons() {
        val controller = mediaController ?: return
        val idx = controller.currentMediaItemIndex
        val count = controller.mediaItemCount

        val hasPrev = idx > 0
        val hasNext = idx in 0 until (count - 1)

        binding.btnPrevFile.alpha = if (hasPrev) 1.0f else 0.4f
        binding.btnNextFile.alpha = if (hasNext) 1.0f else 0.4f
    }

    private fun updateSubtitleButtonState(tracks: Tracks) {
        val hasTextTrack = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }
        val isDisabled = mediaController?.trackSelectionParameters
            ?.disabledTrackTypes
            ?.contains(C.TRACK_TYPE_TEXT) == true
        binding.btnSubtitles.alpha = if (hasTextTrack && !isDisabled) 1.0f else 0.65f
    }

    private fun updateProgressUi() {
        val controller = mediaController ?: return
        if (isSeekBarTracking) return

        val pos = controller.currentPosition.coerceAtLeast(0L)
        val dur = controller.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L

        binding.tvCurrentTime.text = VideoFileScanner.formatDuration(pos)
        binding.tvTotalTime.text = VideoFileScanner.formatDuration(dur)

        if (dur > 0L) {
            binding.seekBar.progress = ((pos * SEEKBAR_MAX) / dur).toInt().coerceIn(0, SEEKBAR_MAX)
        } else {
            binding.seekBar.progress = 0
        }
    }

    private fun updateKeepScreenOn(keepOn: Boolean) {
        if (keepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    companion object {
        private const val EXTRA_PLAYLIST_PATHS = "extra_playlist_paths"
        private const val EXTRA_START_INDEX = "extra_start_index"

        private const val SEEK_STEP_MS = 10_000L
        private const val SEEKBAR_MAX = 1000
        private const val AUTO_HIDE_DELAY_MS = 4_500L
        private const val PROGRESS_UPDATE_MS = 500L

        fun createIntent(
            context: Context,
            playlistPaths: ArrayList<String>,
            startIndex: Int,
        ): Intent {
            return Intent(context, PlayerActivity::class.java).apply {
                putStringArrayListExtra(EXTRA_PLAYLIST_PATHS, playlistPaths)
                putExtra(EXTRA_START_INDEX, startIndex)
            }
        }
    }
}
