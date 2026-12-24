package com.taigashinohara.amateurmusic.playback

import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.SongVersion

/** The version a play of [songId] starts with: the resume version for the
 *  resume song, otherwise the newest starred one (the newest when none is). */
fun LibrarySnapshot.versionToPlay(songId: String): SongVersion? {
    val swv = song(songId) ?: return null
    return when {
        resume?.songId == songId ->
            swv.versions.firstOrNull { it.id == resume.versionId } ?: swv.preferred
        else -> swv.preferred
    }
}
