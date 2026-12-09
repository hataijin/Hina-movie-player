package com.hina.player.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import java.io.File

data class PlaybackProgress(
    val filePath: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
) {
    val progressPercent: Int
        get() = if (durationMs > 0L) {
            ((positionMs * 100L) / durationMs).toInt().coerceIn(0, 100)
        } else {
            0
        }
}

data class LastPlayedInfo(
    val filePath: String,
    val folderPath: String,
)

enum class AddFavoriteResult {
    ADDED,
    ALREADY_EXISTS,
    LIMIT_REACHED,
}

class HinaStorage(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val dbHelper = PlaybackDatabaseHelper(appContext)

    // --- Favorites (up to 3 folders) ---

    fun getFavorites(): List<String> {
        val raw = prefs.getString(KEY_FAVORITES, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val path = array.optString(i)
                    if (path.isNotBlank()) add(path)
                }
            }.take(MAX_FAVORITES)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun isFavorite(folderPath: String): Boolean {
        val normalized = normalizePath(folderPath)
        return getFavorites().any { normalizePath(it) == normalized }
    }

    fun addFavorite(folderPath: String): AddFavoriteResult {
        val normalized = normalizePath(folderPath)
        val current = getFavorites().toMutableList()
        if (current.any { normalizePath(it) == normalized }) {
            return AddFavoriteResult.ALREADY_EXISTS
        }
        if (current.size >= MAX_FAVORITES) {
            return AddFavoriteResult.LIMIT_REACHED
        }
        current.add(normalized)
        saveFavorites(current)
        return AddFavoriteResult.ADDED
    }

    fun removeFavorite(folderPath: String) {
        val normalized = normalizePath(folderPath)
        val updated = getFavorites().filterNot { normalizePath(it) == normalized }
        saveFavorites(updated)
    }

    private fun saveFavorites(paths: List<String>) {
        val array = JSONArray()
        paths.take(MAX_FAVORITES).forEach { array.put(it) }
        prefs.edit().putString(KEY_FAVORITES, array.toString()).apply()
    }

    // --- Last Browsed Folder ---

    fun getLastFolder(): String? = prefs.getString(KEY_LAST_FOLDER, null)

    fun setLastFolder(folderPath: String) {
        prefs.edit().putString(KEY_LAST_FOLDER, normalizePath(folderPath)).apply()
    }

    // --- Last Played File ---

    fun setLastPlayed(filePath: String, folderPath: String) {
        prefs.edit()
            .putString(KEY_LAST_PLAYED_PATH, normalizePath(filePath))
            .putString(KEY_LAST_PLAYED_FOLDER, normalizePath(folderPath))
            .apply()
    }

    fun getLastPlayed(): LastPlayedInfo? {
        val path = prefs.getString(KEY_LAST_PLAYED_PATH, null) ?: return null
        val folder = prefs.getString(KEY_LAST_PLAYED_FOLDER, null)
            ?: File(path).parent
            ?: return null
        return LastPlayedInfo(path, folder)
    }

    fun clearLastPlayedIfMatches(filePath: String) {
        val normalized = normalizePath(filePath)
        val current = prefs.getString(KEY_LAST_PLAYED_PATH, null)
        if (current != null && normalizePath(current) == normalized) {
            prefs.edit()
                .remove(KEY_LAST_PLAYED_PATH)
                .remove(KEY_LAST_PLAYED_FOLDER)
                .apply()
        }
    }

    // --- Per-File Playback Positions ---

    @Synchronized
    fun savePosition(filePath: String, positionMs: Long, durationMs: Long) {
        val normalized = normalizePath(filePath)
        val safePosition = when {
            positionMs < 0L -> 0L
            durationMs > 0L && (durationMs - positionMs) <= COMPLETED_THRESHOLD_MS -> 0L
            durationMs > 0L && positionMs >= (durationMs * 0.985).toLong() -> 0L
            else -> positionMs
        }
        val values = ContentValues().apply {
            put(COL_FILE_PATH, normalized)
            put(COL_POSITION_MS, safePosition)
            put(COL_DURATION_MS, durationMs.coerceAtLeast(0L))
            put(COL_UPDATED_AT, System.currentTimeMillis())
        }
        dbHelper.writableDatabase.insertWithOnConflict(
            TABLE_POSITIONS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    @Synchronized
    fun getPosition(filePath: String): PlaybackProgress? {
        val normalized = normalizePath(filePath)
        dbHelper.readableDatabase.query(
            TABLE_POSITIONS,
            arrayOf(COL_FILE_PATH, COL_POSITION_MS, COL_DURATION_MS, COL_UPDATED_AT),
            "$COL_FILE_PATH = ?",
            arrayOf(normalized),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return PlaybackProgress(
                filePath = cursor.getString(0),
                positionMs = cursor.getLong(1),
                durationMs = cursor.getLong(2),
                updatedAt = cursor.getLong(3),
            )
        }
    }

    @Synchronized
    fun getPositionsForPaths(paths: Collection<String>): Map<String, PlaybackProgress> {
        if (paths.isEmpty()) return emptyMap()
        val result = HashMap<String, PlaybackProgress>(paths.size)
        val db = dbHelper.readableDatabase
        val normalizedList = paths.map { normalizePath(it) }
        // Query in chunks to stay safely below SQLite parameter limits
        normalizedList.chunked(200).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            db.query(
                TABLE_POSITIONS,
                arrayOf(COL_FILE_PATH, COL_POSITION_MS, COL_DURATION_MS, COL_UPDATED_AT),
                "$COL_FILE_PATH IN ($placeholders)",
                chunk.toTypedArray(),
                null,
                null,
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val progress = PlaybackProgress(
                        filePath = cursor.getString(0),
                        positionMs = cursor.getLong(1),
                        durationMs = cursor.getLong(2),
                        updatedAt = cursor.getLong(3),
                    )
                    result[progress.filePath] = progress
                }
            }
        }
        return result
    }

    @Synchronized
    fun deletePosition(filePath: String) {
        val normalized = normalizePath(filePath)
        dbHelper.writableDatabase.delete(
            TABLE_POSITIONS,
            "$COL_FILE_PATH = ?",
            arrayOf(normalized),
        )
    }

    private fun normalizePath(path: String): String {
        return try {
            File(path).canonicalPath
        } catch (_: Exception) {
            File(path).absolutePath
        }
    }

    private class PlaybackDatabaseHelper(context: Context) :
        SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE_POSITIONS (
                    $COL_FILE_PATH TEXT PRIMARY KEY,
                    $COL_POSITION_MS INTEGER NOT NULL,
                    $COL_DURATION_MS INTEGER NOT NULL,
                    $COL_UPDATED_AT INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Initial schema version 1
        }
    }

    companion object {
        const val MAX_FAVORITES = 3
        private const val COMPLETED_THRESHOLD_MS = 4_000L

        private const val PREFS_NAME = "hina_player_prefs"
        private const val KEY_FAVORITES = "favorite_folders"
        private const val KEY_LAST_FOLDER = "last_folder"
        private const val KEY_LAST_PLAYED_PATH = "last_played_path"
        private const val KEY_LAST_PLAYED_FOLDER = "last_played_folder"

        private const val DB_NAME = "hina_player.db"
        private const val DB_VERSION = 1
        private const val TABLE_POSITIONS = "playback_positions"
        private const val COL_FILE_PATH = "file_path"
        private const val COL_POSITION_MS = "position_ms"
        private const val COL_DURATION_MS = "duration_ms"
        private const val COL_UPDATED_AT = "updated_at"
    }
}
