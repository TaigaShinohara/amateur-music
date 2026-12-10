package com.taigashinohara.amateurmusic.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.io.FileNotFoundException

/** Result of one MediaStore scan. [complete] is false when the query
 *  failed (no permission, provider error): an empty [files] from a failed
 *  scan must never be read as "everything was deleted". */
data class ScanOutcome(val files: List<ScannedFile>, val complete: Boolean)

/** Finds audio files in Downloads, voice-recording folders and Music through MediaStore (SPEC_v1 取り込み). */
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

    /** The top-level Music folder. Matched as a path PREFIX, not a
     *  substring: a loose "%Music%" would also pull in app-private
     *  folders like Android/media/<app>/Music. */
    private const val MUSIC_FOLDER = "Music"

    internal fun buildSelection(sdkInt: Int = Build.VERSION.SDK_INT): Pair<String, Array<String>> {
        return if (sdkInt >= Build.VERSION_CODES.Q) {
            val col = MediaStore.Audio.Media.RELATIVE_PATH
            val clauses = folderKeywords.map { "$col LIKE ?" } + "$col LIKE ?"
            val args = folderKeywords.map { "%$it%" } + "$MUSIC_FOLDER/%"
            clauses.joinToString(" OR ") to args.toTypedArray()
        } else {
            @Suppress("DEPRECATION")
            val col = MediaStore.Audio.Media.DATA
            val clauses = folderKeywords.map { "$col LIKE ?" } + "$col LIKE ?"
            val args = folderKeywords.map { "%/$it/%" } + "%/$MUSIC_FOLDER/%"
            clauses.joinToString(" OR ") to args.toTypedArray()
        }
    }

    fun scanDownloads(context: Context): List<ScannedFile> = scan(context).files

    fun scan(context: Context): ScanOutcome {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.RELATIVE_PATH,
        )
        val (selection, args) = buildSelection(Build.VERSION.SDK_INT)
        val out = mutableListOf<ScannedFile>()
        try {
            val cursor = context.contentResolver.query(audioCollection, projection, selection, args, null)
                ?: return ScanOutcome(emptyList(), complete = false)
            cursor.use {
                val idCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleCol = it.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistCol = it.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val durCol = it.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val dateCol = it.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                while (it.moveToNext()) {
                    val uri = ContentUris.withAppendedId(audioCollection, it.getLong(idCol))
                    val artist = if (artistCol >= 0) it.getString(artistCol) else null
                    out += ScannedFile(
                        uri = uri.toString(),
                        fileName = it.getString(nameCol) ?: "audio",
                        titleMeta = if (titleCol >= 0) it.getString(titleCol) else null,
                        durationMs = if (durCol >= 0) it.getLong(durCol) else 0L,
                        dateMs = (if (dateCol >= 0) it.getLong(dateCol) else 0L) * 1000L,
                        artist = artist?.trim()?.takeIf { a ->
                            a.isNotEmpty() && !a.equals("<unknown>", ignoreCase = true)
                        },
                    )
                }
            }
        } catch (_: SecurityException) {
            // Permission not granted yet: the shelf simply stays as it is.
            return ScanOutcome(emptyList(), complete = false)
        } catch (_: Exception) {
            return ScanOutcome(emptyList(), complete = false)
        }
        return ScanOutcome(out, complete = true)
    }

    /**
     * Whether [uriString] still opens. Only a definite "no such file" is
     * [UriState.MISSING]; anything unclear (revoked grant, provider down)
     * is [UriState.UNKNOWN] so a temporary failure never deletes a song.
     */
    fun probe(context: Context, uriString: String): UriState {
        return try {
            val uri = Uri.parse(uriString)
            when (uri.scheme) {
                "file" -> {
                    val path = uri.path ?: return UriState.UNKNOWN
                    if (File(path).exists()) UriState.EXISTS else UriState.MISSING
                }
                "content" -> {
                    val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                    if (pfd != null) {
                        pfd.close()
                        UriState.EXISTS
                    } else {
                        UriState.UNKNOWN
                    }
                }
                else -> UriState.UNKNOWN
            }
        } catch (_: FileNotFoundException) {
            UriState.MISSING
        } catch (_: Exception) {
            UriState.UNKNOWN
        }
    }
}
