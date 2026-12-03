package com.taigashinohara.amateurmusic

import android.content.ComponentName
import androidx.media3.session.SessionToken
import com.taigashinohara.amateurmusic.playback.PlaybackService
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression test for the v0.1.0–v0.6.0 field failure "no song plays":
 * the manifest declared the old androidx.media (Media2) action
 * `androidx.media.session.MediaSessionService`, and Media3's
 * SessionToken(Context, ComponentName) constructor resolves the token by
 * querying the PackageManager for
 * `androidx.media3.session.MediaSessionService` — finding nothing, it
 * threw IllegalArgumentException before any binding happened, so every
 * connection attempt failed deterministically on a real device.
 *
 * This test runs against the app's real merged manifest (Robolectric),
 * so the declaration and the token can never drift apart again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionTokenResolutionTest {

    @Test
    fun sessionTokenResolvesPlaybackServiceAsSessionService() {
        val context = RuntimeEnvironment.getApplication()
        // Through v0.6.0 this constructor threw IllegalArgumentException
        // ("Failed to resolve SessionToken ... Manifest doesn't declare
        // one of either MediaSessionService ...").
        val token = SessionToken(
            context,
            ComponentName(context, PlaybackService::class.java),
        )
        // Since v0.9.0 the service is a MediaLibraryService (Android
        // Auto), so the token resolves as a library service. A plain
        // MediaController still connects to it — a library session is
        // a session — which the app's playback funnel relies on.
        assertEquals(SessionToken.TYPE_LIBRARY_SERVICE, token.type)
        assertEquals(context.packageName, token.packageName)
        assertEquals(
            PlaybackService::class.java.name,
            token.serviceName,
        )
    }
}
