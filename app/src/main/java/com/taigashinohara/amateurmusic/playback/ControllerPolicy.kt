package com.taigashinohara.amateurmusic.playback

/**
 * What each controller that connects to the playback session may do.
 *
 * - Playback control (the standard Player commands) and now-playing
 *   metadata: open to every controller, like Media3's default and like
 *   other music apps. Earphone buttons, Bluetooth, lock screen, watches,
 *   car units and assistants arrive under vendor-specific package names
 *   that cannot be listed exhaustively; refusing an unknown one would make
 *   the player silently stop responding, which is worse than exposing the
 *   current title.
 * - Browsing the library tree (root / children / item): the full song list
 *   (titles, artists, versions) is more than "what is playing". It is open
 *   to the app itself, system-trusted controllers, the media notification,
 *   Android Auto and a few known system / companion packages. An unknown
 *   package may still play and read now-playing, just not walk the library.
 *   Playback does not depend on browsing.
 * - App-specific custom commands (sleep timer): the app itself only.
 */
object ControllerPolicy {

    /** What the session knows about the connecting controller. */
    data class Caller(
        val packageName: String,
        /** Media3's own judgement: system-trusted (media-control permission
         *  or enabled notification listener) or same app. */
        val isTrusted: Boolean,
        val isMediaNotificationController: Boolean,
        val isAutomotiveController: Boolean,
        val isAutoCompanionController: Boolean,
    )

    /** System / Google packages that front the session and may browse even
     *  where the checks on [Caller] do not flag them on every Android
     *  version (Bluetooth AVRCP browsing, assistants, Wear OS, Auto). */
    private val knownSystemPackages = setOf(
        "android",
        "com.android.systemui",
        "com.android.bluetooth",
        "com.google.android.projection.gearhead",
        "com.google.android.carassistant",
        "com.google.android.googlequicksearchbox",
        "com.google.android.autosimulator",
        "com.google.android.wearable.app",
    )

    /** Library browsing (onGetLibraryRoot / onGetChildren / onGetItem /
     *  search): the app, system-trusted controllers, Auto and system packages. */
    fun mayBrowse(caller: Caller, ownPackage: String): Boolean =
        caller.packageName == ownPackage ||
            caller.isTrusted ||
            caller.isMediaNotificationController ||
            caller.isAutomotiveController ||
            caller.isAutoCompanionController ||
            caller.packageName in knownSystemPackages

    /** Only the app itself may change app state (sleep timer). */
    fun mayUseCustomCommands(callerPackage: String, ownPackage: String): Boolean =
        callerPackage == ownPackage
}
