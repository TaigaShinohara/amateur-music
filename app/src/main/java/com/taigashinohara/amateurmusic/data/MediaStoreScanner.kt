package com.taigashinohara.amateurmusic.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/** Finds audio files in Downloads and voice-recording folders through MediaStore (SPEC_v1 取り込み). */
object MediaStoreScanner {

    val audioCollection: Uri
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

    private val folderKeywords = listOf(
        "Download",
        "Recordings",
        "SoundRecorder",
        "Voice Recorder",
    )

    internal fun buildSelection(sdkInt: Int = Build.VERSION.SDK_INT): Pair<String, Array<String>> {
        return if (sdkInt >= Build.VERSION_CODES.Q) {
            val col = MediaStore.Audio.Media.RELATIVE_PATH
            val clause = folderKeywords.joinToString(" OR ") { "$col LIKE ?" }
            val args = folderKeywords.map { "%$it%" }.toTypedArray()
            clause to args
        } else {
            @Suppress("DEPRECATION")
            val col = MediaStore.Audio.Media.DATA
            val clause = folderKeywords.joinToString(" OR ") { "$col LIKE ?" }
            val args = folderKeywords.map { "%/$it/%" }.toTypedArray()
            clause to args
        }
    }

    fun scanDownloads(context: Context): List<ScannedFile> {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.RELATIVE_PATH,
        )
        val (selection, args) = buildSelection(Build.VERSION.SDK_INT)
        val out = mutableListOf<ScannedFile>()
        try {
            context.contentResolver.query(audioCollection, projection, selection, args, null)
                ?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                    val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                    val durCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                    val dateCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                    while (cursor.moveToNext()) {
                        val uri = ContentUris.withAppendedId(audioCollection, cursor.getLong(idCol))
                        out += ScannedFile(
                            uri = uri.toString(),
                            fileName = cursor.getString(nameCol) ?: "audio",
                            titleMeta = if (titleCol >= 0) cursor.getString(titleCol) else null,
                            durationMs = if (durCol >= 0) cursor.getLong(durCol) else 0L,
                            dateMs = (if (dateCol >= 0) cursor.getLong(dateCol) else 0L) * 1000L,
                        )
                    }
                }
        } catch (_: SecurityException) {
            // Permission not granted yet: the shelf simply stays as it is.
            return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }
        return out
    }
}
