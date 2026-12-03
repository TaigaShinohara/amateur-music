package com.taigashinohara.amateurmusic

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.widget.RemoteViews
import com.taigashinohara.amateurmusic.ui.Ui

/**
 * Widget: the last-played song, tap to open the app (FLOW_v1).
 *
 * DR-08 rework: the old face carried a decorative ▶ that looked like a
 * play button but only opened the app, a fixed white background in dark
 * mode, and one fixed artwork color for every song. Now: no ▶ (the face
 * is honestly "last song — tap to open"), day/night colors come from
 * values/ + values-night/, and the artwork bitmap is drawn in the song's
 * own palette color, the same color as its in-app tile.
 */
class PlayerWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, buildViews(context))
    }

    companion object {
        // Ui.ARTWORK_PALETTE[0] (dusty rose) — the no-song-yet default.
        private const val DEFAULT_ART_COLOR = 0xFFB45A63.toInt()

        fun buildViews(context: Context): RemoteViews {
            val prefs = context.getSharedPreferences("widget", Context.MODE_PRIVATE)
            val title = prefs.getString("nowTitle", null) ?: "アマチュアミュージック"
            // Minimal audit R6: the no-song default subtitle was the
            // app-name restatement 「自分の生成曲の棚」 (removed with the
            // CONCEPT_v2 subtitle mandate, v0.8.0). The honest no-song
            // state is "nothing played yet".
            val sub = prefs.getString("nowSub", null)?.takeIf { it.isNotEmpty() }
                ?: "まだ聞いていません"
            val songId = prefs.getString("nowSongId", null)
            val views = RemoteViews(context.packageName, R.layout.widget_player)
            views.setTextViewText(R.id.widget_title, title)
            views.setTextViewText(R.id.widget_sub, sub)
            views.setImageViewBitmap(R.id.widget_art, artworkBitmap(songId))
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, open)
            return views
        }

        /** Rounded-square tile in the song's color with the ♪ mark, drawn
         *  as a bitmap because RemoteViews cannot recolor a drawable. */
        private fun artworkBitmap(songId: String?): Bitmap {
            val size = 144
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val base = songId?.let { Ui.artworkBaseColor(it) } ?: DEFAULT_ART_COLOR
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = base }
            // 36px at this bitmap size ≈ the in-app 12dp tile radius.
            canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), 36f, 36f, fill)
            val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = size * 0.5f
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val y = size / 2f - (mark.descent() + mark.ascent()) / 2f
            canvas.drawText("♪", size / 2f, y, mark)
            return bmp
        }

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, PlayerWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                for (id in ids) manager.updateAppWidget(id, buildViews(context))
            }
        }
    }
}
