package com.taigashinohara.amateurmusic.playback

/**
 * Which controllers may connect to the playback session. The default of
 * Media3 is "everyone"; a session that can be driven by any installed app
 * would let it start, stop and read the library's song list. The app
 * itself, the system's media UI (notification, lock screen, Bluetooth /
 * headset buttons arrive as trusted controllers) and Android Auto are
 * allowed; anything else is refused.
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

    /** System / Google packages that front the session without being
     *  flagged by the checks above on every Android version. */
    private val knownSystemPackages = setOf(
        "android",
        "com.android.systemui",
        "com.android.bluetooth",
        "com.google.android.projection.gearhead",
        "com.google.android.carassistant",
        "com.google.android.googlequicksearchbox",
        "com.google.android.autosimulator",
    )

    fun isAllowed(caller: Caller, ownPackage: String): Boolean =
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
