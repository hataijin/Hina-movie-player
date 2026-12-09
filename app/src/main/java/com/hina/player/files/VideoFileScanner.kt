package com.hina.player.files

import android.os.Environment
import com.hina.player.data.PlaybackProgress
import com.hina.player.subtitle.SubtitleUtils
import java.io.File
import java.util.Locale

sealed class BrowserItem {
    data class ParentFolder(val directory: File) : BrowserItem()

    data class FolderItem(
        val file: File,
        val name: String,
        val videoCount: Int,
        val subFolderCount: Int,
        val isFavorite: Boolean,
    ) : BrowserItem()

    data class VideoItem(
        val file: File,
        val name: String,
        val sizeBytes: Long,
        val hasExternalSubtitle: Boolean,
        val progress: PlaybackProgress?,
    ) : BrowserItem()
}

object VideoFileScanner {

    val VIDEO_EXTENSIONS: Set<String> = setOf(
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm",
        "m4v", "3gp", "3g2", "ts", "m2ts", "mts", "mpg",
        "mpeg", "vob", "rmvb", "rm", "asf", "f4v", "ogv",
    )

    fun getUserStorageRoot(): File {
        return Environment.getExternalStorageDirectory()
    }

    fun isInsideUserStorage(dir: File): Boolean {
        val rootPath = canonicalPathSafe(getUserStorageRoot())
        val dirPath = canonicalPathSafe(dir)
        return dirPath == rootPath || dirPath.startsWith("$rootPath${File.separator}")
    }

    fun isRoot(dir: File): Boolean {
        return canonicalPathSafe(dir) == canonicalPathSafe(getUserStorageRoot())
    }

    fun getRelativeDisplayPath(dir: File): String {
        val rootPath = canonicalPathSafe(getUserStorageRoot())
        val dirPath = canonicalPathSafe(dir)
        return when {
            dirPath == rootPath -> "내장 저장소"
            dirPath.startsWith("$rootPath${File.separator}") ->
                "내장 저장소 / " + dirPath.removePrefix("$rootPath${File.separator}")
                    .replace(File.separator, " / ")
            else -> dir.name.ifBlank { dirPath }
        }
    }

    fun getShortDisplayPath(dir: File): String {
        val rootPath = canonicalPathSafe(getUserStorageRoot())
        val dirPath = canonicalPathSafe(dir)
        return when {
            dirPath == rootPath -> "내장 저장소"
            dirPath.startsWith("$rootPath${File.separator}") ->
                dirPath.removePrefix("$rootPath${File.separator}")
            else -> dirPath
        }
    }

    fun isVideoFile(file: File): Boolean {
        if (!file.isFile) return false
        val ext = file.extension.lowercase(Locale.ROOT)
        return ext in VIDEO_EXTENSIONS
    }

    fun listVideosInFolder(folder: File): List<File> {
        if (!folder.exists() || !folder.isDirectory || !isInsideUserStorage(folder)) {
            return emptyList()
        }
        val children = folder.listFiles() ?: return emptyList()
        return children
            .filter { !it.name.startsWith(".") && isVideoFile(it) }
            .sortedWith(NaturalFileComparator)
    }

    fun scanDirectory(
        directory: File,
        favoritePaths: Set<String>,
        positionsByPath: Map<String, PlaybackProgress>,
    ): List<BrowserItem> {
        val targetDir = if (directory.exists() && directory.isDirectory && isInsideUserStorage(directory)) {
            directory
        } else {
            getUserStorageRoot()
        }

        val items = mutableListOf<BrowserItem>()
        if (!isRoot(targetDir)) {
            val parent = targetDir.parentFile
            if (parent != null && isInsideUserStorage(parent)) {
                items.add(BrowserItem.ParentFolder(parent))
            }
        }

        val children = targetDir.listFiles()?.toList().orEmpty()
        val normalizedFavorites = favoritePaths.map { canonicalPathSafe(File(it)) }.toSet()

        val folders = children
            .filter { child ->
                child.isDirectory &&
                    !child.name.startsWith(".") &&
                    !isRestrictedAndroidFolder(child) &&
                    child.canRead()
            }
            .sortedWith(NaturalFileComparator)

        for (folder in folders) {
            val subChildren = folder.listFiles()
            var videoCount = 0
            var subFolderCount = 0
            if (subChildren != null) {
                for (sub in subChildren) {
                    if (sub.name.startsWith(".")) continue
                    if (sub.isDirectory && !isRestrictedAndroidFolder(sub)) {
                        subFolderCount++
                    } else if (isVideoFile(sub)) {
                        videoCount++
                    }
                }
            }
            items.add(
                BrowserItem.FolderItem(
                    file = folder,
                    name = folder.name,
                    videoCount = videoCount,
                    subFolderCount = subFolderCount,
                    isFavorite = canonicalPathSafe(folder) in normalizedFavorites,
                )
            )
        }

        val subtitleBaseNames = SubtitleUtils.collectSubtitleBaseNames(children)

        val videos = children
            .filter { !it.name.startsWith(".") && isVideoFile(it) }
            .sortedWith(NaturalFileComparator)

        for (video in videos) {
            val canonical = canonicalPathSafe(video)
            val baseLower = video.nameWithoutExtension.lowercase(Locale.ROOT)
            val hasSub = subtitleBaseNames.any { subBase ->
                subBase == baseLower || subBase.startsWith("$baseLower.")
            }
            items.add(
                BrowserItem.VideoItem(
                    file = video,
                    name = video.name,
                    sizeBytes = video.length(),
                    hasExternalSubtitle = hasSub,
                    progress = positionsByPath[canonical],
                )
            )
        }

        return items
    }

    private fun isRestrictedAndroidFolder(dir: File): Boolean {
        val rootPath = canonicalPathSafe(getUserStorageRoot())
        val dirPath = canonicalPathSafe(dir)
        val androidData = "$rootPath${File.separator}Android${File.separator}data"
        val androidObb = "$rootPath${File.separator}Android${File.separator}obb"
        return dirPath.equals(androidData, ignoreCase = true) ||
            dirPath.equals(androidObb, ignoreCase = true)
    }

    fun canonicalPathSafe(file: File): String {
        return try {
            file.canonicalPath
        } catch (_: Exception) {
            file.absolutePath
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatDuration(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L)) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatSignedDelta(deltaMs: Long): String {
        val sign = if (deltaMs >= 0L) "+" else "-"
        val absMs = kotlin.math.abs(deltaMs)
        return "$sign${formatDuration(absMs)}"
    }

    /**
     * Natural alphanumeric comparator so "Episode 2.mp4" sorts before "Episode 10.mp4".
     */
    object NaturalFileComparator : Comparator<File> {
        override fun compare(a: File, b: File): Int {
            return compareNatural(a.name.lowercase(Locale.ROOT), b.name.lowercase(Locale.ROOT))
        }

        private fun compareNatural(s1: String, s2: String): Int {
            var i1 = 0
            var i2 = 0
            while (i1 < s1.length && i2 < s2.length) {
                val c1 = s1[i1]
                val c2 = s2[i2]
                if (c1.isDigit() && c2.isDigit()) {
                    var n1 = 0L
                    var len1 = 0
                    while (i1 < s1.length && s1[i1].isDigit()) {
                        if (len1 < 18) n1 = n1 * 10 + (s1[i1] - '0')
                        i1++
                        len1++
                    }
                    var n2 = 0L
                    var len2 = 0
                    while (i2 < s2.length && s2[i2].isDigit()) {
                        if (len2 < 18) n2 = n2 * 10 + (s2[i2] - '0')
                        i2++
                        len2++
                    }
                    if (n1 != n2) return n1.compareTo(n2)
                    if (len1 != len2) return len1.compareTo(len2)
                } else {
                    if (c1 != c2) return c1.compareTo(c2)
                    i1++
                    i2++
                }
            }
            return s1.length.compareTo(s2.length)
        }
    }
}
