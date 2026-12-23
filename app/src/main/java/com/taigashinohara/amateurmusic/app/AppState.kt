package com.taigashinohara.amateurmusic.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import androidx.activity.ComponentActivity
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.playback.QueueState
import com.taigashinohara.amateurmusic.ui.ShelfFilter
import com.taigashinohara.amateurmusic.ui.ShelfSort
import java.util.concurrent.ExecutorService

/**
 * What the screen is showing right now. Main-thread only. The controllers
 * ([PlaybackController], [QueueController], [SheetController], ...) each own
 * a mechanism; the facts they all read and write live here.
 */
class AppState {
    /** The library as last read; every list is drawn from it. */
    var snapshot: LibrarySnapshot? = null

    /** 0 棚 / 1 入れる. The player lives in the mini player's expanded sheet. */
    var tab = 0
    var filter = ShelfFilter.RECENT
    var sort = ShelfSort.NEWEST
    var searchOpen = false
    var searchQuery = ""

    /** Set when the search was just opened, so its field takes focus. */
    var justOpenedSearch = false

    var sheetOpen = false

    /** Player sheet segment: 0 歌詞 / 1 つぎ / 2 作った時. */
    var sheetTab = 0

    /** The version on screen / loaded in the player. */
    var currentVersionId: String? = null

    /** The song the player actually holds (set when a play executes and on
     *  every media-item transition). */
    var loadedSongId: String? = null

    /** Something was played (or sought) since this screen opened. Until then
     *  the shelf leads with the 続きから card and there is no mini player;
     *  afterwards it is the other way round. One of the two, never both. */
    var playerTouched = false

    /** The 続きから card is what the last render put on the shelf. */
    var resumeCardShown = false
    var playbackSpeed = 1.0f

    /** Mirror of the sleep timer. The timer itself runs in the playback
     *  service (it must outlive the activity); these follow the session
     *  extras. In local-fallback mode the fallback controller owns it. */
    var sleepDeadlineMs: Long? = null
    var sleepEndOfTrack = false

    /** The play queue as an explicit model, mirrored to the player with
     *  primitive ops and persisted for restart restore. */
    val queue = QueueState()
}

/** The activity's own rendering entry points, which the controllers call
 *  after changing state. */
interface ScreenHost {
    /** Renders now: a direct user action's feedback must be immediate. */
    fun render()

    /** Coalesced render: a burst of player callbacks folds into one rebuild. */
    fun scheduleRender()

    /** Re-reads the library and adopts it as the new snapshot. */
    fun refresh()

    /** Takes [snap] as the screen's truth and brings the player in line. */
    fun adoptSnapshot(snap: LibrarySnapshot)
}

/** The activity-wide services every controller needs. */
class AppEnv(
    val activity: ComponentActivity,
    val library: Library,
    /** Library work and scans run here, one at a time. */
    val io: ExecutorService,
    val mainHandler: Handler,
    val state: AppState = AppState(),
) {
    /** Set once the activity is gone: late callbacks must do nothing. */
    var destroyed = false

    lateinit var screen: ScreenHost

    fun prefs(): SharedPreferences =
        activity.getSharedPreferences("amateur", Context.MODE_PRIVATE)
}
