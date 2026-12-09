package com.hina.player.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.hina.player.files.VideoFileScanner
import com.hina.player.subtitle.SubtitleUtils
import java.io.File

object MediaItemFactory {

    const val EXTRA_FILE_PATH = "hina_file_path"
    const val EXTRA_FOLDER_PATH = "hina_folder_path"

    fun createMediaItem(
        context: Context,
        videoFile: File,
        extraSubtitleFile: File? = null,
    ): MediaItem {
        val canonicalPath = VideoFileScanner.canonicalPathSafe(videoFile)
        val folderPath = videoFile.parentFile?.let { VideoFileScanner.canonicalPathSafe(it) }.orEmpty()

        val subtitleFiles = LinkedHashMap<String, File>()
        if (extraSubtitleFile != null && extraSubtitleFile.exists()) {
            subtitleFiles[VideoFileScanner.canonicalPathSafe(extraSubtitleFile)] = extraSubtitleFile
        }
        SubtitleUtils.findMatchingSubtitles(videoFile).forEach { sub ->
            val subPath = VideoFileScanner.canonicalPathSafe(sub)
            subtitleFiles.putIfAbsent(subPath, sub)
        }

        val subtitleConfigs = subtitleFiles.values.mapIndexedNotNull { index, subFile ->
            SubtitleUtils.buildSubtitleConfiguration(
                context = context,
                subtitleFile = subFile,
                isDefault = index == 0,
            )
        }

        val extras = Bundle().apply {
            putString(EXTRA_FILE_PATH, canonicalPath)
            putString(EXTRA_FOLDER_PATH, folderPath)
        }

        val metadata = MediaMetadata.Builder()
            .setTitle(videoFile.name)
            .setDisplayTitle(videoFile.nameWithoutExtension)
            .setArtist(videoFile.parentFile?.name ?: "Hina player")
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(canonicalPath)
            .setUri(Uri.fromFile(videoFile))
            .setMediaMetadata(metadata)
            .setSubtitleConfigurations(subtitleConfigs)
            .build()
    }
}
