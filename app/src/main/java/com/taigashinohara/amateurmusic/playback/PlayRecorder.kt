package com.taigashinohara.amateurmusic.playback

/**
 * Decides when a listen counts for the play history / "heard" flag, so the
 * service can record it without any UI present.
 *
 * A track counts the first time it is actually PLAYING after becoming the
 * current item (a paused restore, or a track skipped past without sound,
 * is not a listen). Pausing and resuming the same track does not count
 * again; starting a new playlist does, even when it starts with the same
 * track.
 */
class PlayRecorder {

    private var current: String? = null
    private var lastRecorded: String? = null

    /** The current item changed. [playlistReplaced] = a new playlist was
     *  loaded (not a skip within the existing one). */
    fun onCurrentItem(mediaId: String?, playlistReplaced: Boolean) {
        current = mediaId
        if (playlistReplaced) lastRecorded = null
    }

    /** Playback is audible now. Returns the media id to record, or null
     *  when this track was already recorded. */
    fun onPlaying(): String? {
        val id = current ?: return null
        if (id == lastRecorded) return null
        lastRecorded = id
        return id
    }
}
