package com.taigashinohara.amateurmusic.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/** Finds audio files in Downloads through MediaStore (SPEC_v1 取り込み). */
object MediaStoreScanner {

    val audioCollection: Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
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
        val selection: String
        val args: Array<String>
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selection = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
            args = arrayOf("%Download%")
        } else {
            selection = "${MediaStore.Audio.Media.DATA} LIKE ?"
            args = arrayOf("%/Download/%")
        }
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
