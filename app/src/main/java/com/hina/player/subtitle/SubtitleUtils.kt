package com.hina.player.subtitle

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.abs

object SubtitleUtils {

    val SUBTITLE_EXTENSIONS: Set<String> = setOf(
        "srt", "vtt", "ass", "ssa", "ttml", "smi", "sami",
    )

    fun isSubtitleFile(file: File): Boolean {
        return file.isFile && file.extension.lowercase(Locale.ROOT) in SUBTITLE_EXTENSIONS
    }

    fun collectSubtitleBaseNames(files: List<File>): Set<String> {
        return files
            .filter { isSubtitleFile(it) }
            .map { it.nameWithoutExtension.lowercase(Locale.ROOT) }
            .toSet()
    }

    /**
     * Finds external subtitle files in the same directory whose base name matches the video file
     * (e.g. "Movie.mp4" matches "Movie.srt", "Movie.ko.srt", "Movie.smi").
     */
    fun findMatchingSubtitles(videoFile: File): List<File> {
        val parent = videoFile.parentFile ?: return emptyList()
        val siblings = parent.listFiles() ?: return emptyList()
        val videoBase = videoFile.nameWithoutExtension.lowercase(Locale.ROOT)
        return siblings
            .filter { file ->
                if (!isSubtitleFile(file)) return@filter false
                val subBase = file.nameWithoutExtension.lowercase(Locale.ROOT)
                subBase == videoBase || subBase.startsWith("$videoBase.")
            }
            .sortedBy { file ->
                // Prefer exact base match first, then srt/vtt/smi
                val subBase = file.nameWithoutExtension.lowercase(Locale.ROOT)
                val exactRank = if (subBase == videoBase) 0 else 1
                val extRank = when (file.extension.lowercase(Locale.ROOT)) {
                    "srt" -> 0
                    "vtt" -> 1
                    "smi", "sami" -> 2
                    "ass", "ssa" -> 3
                    else -> 4
                }
                exactRank * 10 + extRank
            }
    }

    /**
     * Lists all subtitle files inside the video's folder (for manual selection).
     */
    fun findAllSubtitlesInFolder(videoFile: File): List<File> {
        val parent = videoFile.parentFile ?: return emptyList()
        val siblings = parent.listFiles() ?: return emptyList()
        return siblings
            .filter { !it.name.startsWith(".") && isSubtitleFile(it) }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    /**
     * Converts/normalizes a subtitle file (handling EUC-KR/MS949 encoding and .smi -> .vtt conversion)
     * and returns a Media3 SubtitleConfiguration.
     */
    fun buildSubtitleConfiguration(
        context: Context,
        subtitleFile: File,
        isDefault: Boolean = false,
    ): MediaItem.SubtitleConfiguration? {
        if (!subtitleFile.exists() || !subtitleFile.canRead()) return null
        val ext = subtitleFile.extension.lowercase(Locale.ROOT)

        return try {
            val preparedFile: File
            val mimeType: String

            when (ext) {
                "smi", "sami" -> {
                    val text = readTextWithEncodingDetection(subtitleFile)
                    val vttContent = convertSmiToWebVtt(text)
                    preparedFile = writeCacheSubtitle(context, subtitleFile, ".vtt", vttContent)
                    mimeType = MimeTypes.TEXT_VTT
                }
                "srt" -> {
                    preparedFile = ensureUtf8Copy(context, subtitleFile, ".srt")
                    mimeType = MimeTypes.APPLICATION_SUBRIP
                }
                "vtt" -> {
                    preparedFile = ensureUtf8Copy(context, subtitleFile, ".vtt")
                    mimeType = MimeTypes.TEXT_VTT
                }
                "ass", "ssa" -> {
                    preparedFile = ensureUtf8Copy(context, subtitleFile, ".$ext")
                    mimeType = MimeTypes.TEXT_SSA
                }
                "ttml" -> {
                    preparedFile = ensureUtf8Copy(context, subtitleFile, ".ttml")
                    mimeType = MimeTypes.APPLICATION_TTML
                }
                else -> return null
            }

            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(preparedFile))
                .setMimeType(mimeType)
                .setLabel(subtitleFile.name)
                .setId(subtitleFile.absolutePath)
                .setSelectionFlags(if (isDefault) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads text with automatic BOM / UTF-8 / MS949 (Korean EUC-KR superset) detection.
     */
    internal fun readTextWithEncodingDetection(file: File): String {
        val bytes = file.readBytes()
        if (bytes.isEmpty()) return ""

        // UTF-8 BOM
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }

        // UTF-16 LE BOM
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }

        // UTF-16 BE BOM
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }

        // Try strict UTF-8 decoding first
        val utf8Decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        try {
            return utf8Decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            // Fall back to MS949 / EUC-KR for legacy Korean subtitle files
        }

        val koreanCharset = try {
            Charset.forName("MS949")
        } catch (_: Exception) {
            try {
                Charset.forName("EUC-KR")
            } catch (_: Exception) {
                StandardCharsets.UTF_8
            }
        }
        return String(bytes, koreanCharset)
    }

    private fun ensureUtf8Copy(context: Context, sourceFile: File, targetExt: String): File {
        val text = readTextWithEncodingDetection(sourceFile)
        return writeCacheSubtitle(context, sourceFile, targetExt, text)
    }

    private fun writeCacheSubtitle(
        context: Context,
        sourceFile: File,
        targetExt: String,
        content: String,
    ): File {
        val cacheDir = File(context.cacheDir, "subtitles").apply { mkdirs() }
        val key = abs("${sourceFile.absolutePath}_${sourceFile.lastModified()}".hashCode())
        val outFile = File(cacheDir, "sub_${key}$targetExt")
        outFile.writeText(content, StandardCharsets.UTF_8)
        return outFile
    }

    /**
     * Converts SAMI (.smi) markup to standard WebVTT format for Media3 playback.
     */
    internal fun convertSmiToWebVtt(smiContent: String): String {
        val syncRegex = Regex(
            pattern = "<SYNC\\s+Start\\s*=\\s*\"?(\\d+)\"?[^>]*>(.*?)(?=<SYNC\\s+Start|</BODY>|</SAMI>|$)",
            options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val brRegex = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
        val tagRegex = Regex("<[^>]+>")

        data class Cue(val startMs: Long, val text: String)

        val cues = mutableListOf<Cue>()
        for (match in syncRegex.findAll(smiContent)) {
            val startMs = match.groupValues[1].toLongOrNull() ?: continue
            var rawBody = match.groupValues[2]
            rawBody = brRegex.replace(rawBody, "\n")
            rawBody = tagRegex.replace(rawBody, "")
            rawBody = decodeHtmlEntities(rawBody)
            val cleaned = rawBody
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
                .trim()
            cues.add(Cue(startMs, cleaned))
        }

        val sorted = cues.sortedBy { it.startMs }
        val sb = StringBuilder("WEBVTT\n\n")
        for (i in sorted.indices) {
            val cue = sorted[i]
            if (cue.text.isBlank()) continue
            val nextStart = sorted.getOrNull(i + 1)?.startMs ?: (cue.startMs + 4_000L)
            val endMs = if (nextStart > cue.startMs) {
                minOf(nextStart, cue.startMs + 8_000L)
            } else {
                cue.startMs + 3_000L
            }
            sb.append(formatVttTime(cue.startMs))
                .append(" --> ")
                .append(formatVttTime(endMs))
                .append('\n')
                .append(cue.text)
                .append("\n\n")
        }
        return sb.toString()
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&nbsp;", " ", ignoreCase = true)
            .replace("&lt;", "<", ignoreCase = true)
            .replace("&gt;", ">", ignoreCase = true)
            .replace("&amp;", "&", ignoreCase = true)
            .replace("&quot;", "\"", ignoreCase = true)
            .replace("&#39;", "'", ignoreCase = true)
            .replace("&apos;", "'", ignoreCase = true)
    }

    private fun formatVttTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    }
}
