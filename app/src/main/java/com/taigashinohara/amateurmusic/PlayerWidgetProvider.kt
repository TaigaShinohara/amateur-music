package com.taigashinohara.amateurmusic

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.taigashinohara.amateurmusic.data.EmbeddedArtwork
import com.taigashinohara.amateurmusic.data.Waveforms
import com.taigashinohara.amateurmusic.playback.PlaybackService
import com.taigashinohara.amateurmusic.ui.Ui
import com.taigashinohara.amateurmusic.ui.WaveTile

/**
 * Widget: the last-played song (jacket when the file has one), a real
 * play/pause button and a next button, and a tap on the rest opens the app.
 * Until a first song was played the buttons have nothing to act on, so they
 * open the app too.
 *
 * The playback service publishes the now-playing state (title, song,
 * playing flag) on every track change and play/pause, so the face is right
 * even when the app was never opened this session. The buttons talk to the
 * same session as the notification: they connect a short-lived controller,
 * send the command and let go.
 */
class PlayerWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, buildViews(context))
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != null && (action == ACTION_TOGGLE || action == ACTION_NEXT)) {
            handleTransport(context.applicationContext, action, goAsync())
        } else {
            super.onReceive(context, intent)
        }
    }

    companion object {
        const val ACTION_TOGGLE = "com.taigashinohara.amateurmusic.widget.TOGGLE"
        const val ACTION_NEXT = "com.taigashinohara.amateurmusic.widget.NEXT"

        // The tile before any song was played (one of Ui.SONG_COLORS).
        private const val DEFAULT_ART_COLOR = 0xFF5B5573.toInt()
        private const val PREFS = "widget"
        private const val ART_PX = 144

        /** How long a button tap waits for the restored queue to appear
         *  in a freshly started service before giving up. */
        private const val QUEUE_WAIT_STEP_MS = 200L
        private const val QUEUE_WAIT_MAX_STEPS = 25

        fun saveNowPlaying(
            context: Context,
            title: String,
            songId: String?,
            versionId: String,
            sub: String,
            uri: String,
        ) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("nowTitle", title)
                .putString("nowSongId", songId)
                .putString("nowVersionId", versionId)
                .putString("nowSub", sub)
                .putString("nowUri", uri)
                .apply()
        }

        fun savePlaying(context: Context, playing: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("isPlaying", playing)
                .apply()
        }

        fun buildViews(context: Context): RemoteViews {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val nowTitle = prefs.getString("nowTitle", null)
            val title = nowTitle ?: "アマチュアミュージック"
            // The honest no-song state is "nothing played yet".
            val sub = prefs.getString("nowSub", null)?.takeIf { it.isNotEmpty() }
                ?: "まだ聞いていません"
            val songId = prefs.getString("nowSongId", null)
            val versionId = prefs.getString("nowVersionId", null)
            val playing = prefs.getBoolean("isPlaying", false)
            val views = RemoteViews(context.packageName, R.layout.widget_player)
            views.setTextViewText(R.id.widget_title, title)
            views.setTextViewText(R.id.widget_sub, sub)
            views.setImageViewBitmap(R.id.widget_art, artworkBitmap(context, songId, versionId, prefs.getString("nowUri", null)))
            views.setImageViewResource(
                R.id.widget_play,
                if (playing) R.drawable.ic_pause else R.drawable.ic_play,
            )
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, open)
            if (nowTitle == null) {
                for (button in intArrayOf(R.id.widget_play, R.id.widget_next)) {
                    views.setContentDescription(button, "アプリを開く")
                    views.setOnClickPendingIntent(button, open)
                }
            } else {
                views.setContentDescription(R.id.widget_play, if (playing) "一時停止" else "再生")
                views.setContentDescription(R.id.widget_next, "次の曲")
                views.setOnClickPendingIntent(R.id.widget_play, broadcast(context, ACTION_TOGGLE, 1))
                views.setOnClickPendingIntent(R.id.widget_next, broadcast(context, ACTION_NEXT, 2))
            }
            return views
        }

        private fun broadcast(context: Context, action: String, requestCode: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context, requestCode,
                Intent(context, PlayerWidgetProvider::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        /** The song's jacket (rounded) when one is cached; otherwise the
         *  same waveform tile the app shows. Drawn as a
         *  bitmap because RemoteViews cannot recolor a drawable. */
        private fun artworkBitmap(
            context: Context, songId: String?, versionId: String?, uri: String?,
        ): Bitmap {
            val size = ART_PX
            val radius = 36f // ≈ the in-app 12dp tile radius at this size
            val jacket = versionId?.let {
                EmbeddedArtwork.bitmap(EmbeddedArtwork.cachedBytes(context, it), size * 2)
            }
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            if (jacket != null) {
                val scaled = Bitmap.createScaledBitmap(jacket, size, size, true)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                }
                canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), radius, radius, paint)
                return bmp
            }
            val base = songId?.let { Ui.artworkBaseColor(it) } ?: DEFAULT_ART_COLOR
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = base }
            val box = RectF(0f, 0f, size.toFloat(), size.toFloat())
            canvas.drawRoundRect(box, radius, radius, fill)
            WaveTile.drawTileBars(canvas, box, uri?.let { Waveforms.cached(context, it) })
            return bmp
        }

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, PlayerWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                for (id in ids) manager.updateAppWidget(id, buildViews(context))
            }
        }

        /**
         * Runs a transport button on the playback session. A short-lived
         * controller is connected, the command sent, and the controller
         * released; [pending] keeps this receiver alive meanwhile. If the
         * service was just started (process death) its saved queue is
         * restored asynchronously, so the command waits briefly for items.
         */
        private fun handleTransport(
            context: Context,
            action: String,
            pending: BroadcastReceiver.PendingResult,
        ) {
            val main = Handler(Looper.getMainLooper())
            try {
                val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
                val future = MediaController.Builder(context, token).buildAsync()
                fun finish() {
                    MediaController.releaseFuture(future)
                    pending.finish()
                }
                future.addListener({
                    val controller = try {
                        future.get()
                    } catch (_: Exception) {
                        finish()
                        return@addListener
                    }
                    var step = 0
                    val attempt = object : Runnable {
                        override fun run() {
                            if (controller.mediaItemCount == 0 && step++ < QUEUE_WAIT_MAX_STEPS) {
                                main.postDelayed(this, QUEUE_WAIT_STEP_MS)
                                return
                            }
                            if (controller.mediaItemCount > 0) {
                                if (action == ACTION_TOGGLE) {
                                    if (controller.isPlaying) {
                                        controller.pause()
                                    } else {
                                        when (controller.playbackState) {
                                            Player.STATE_ENDED -> controller.seekToDefaultPosition()
                                            Player.STATE_IDLE -> controller.prepare()
                                        }
                                        controller.play()
                                    }
                                } else {
                                    controller.seekToNextMediaItem()
                                }
                            }
                            // Let the command leave before the connection goes.
                            main.postDelayed({ finish() }, 300L)
                        }
                    }
                    attempt.run()
                }, ContextCompat.getMainExecutor(context))
            } catch (_: Exception) {
                pending.finish()
            }
        }
    }
}
