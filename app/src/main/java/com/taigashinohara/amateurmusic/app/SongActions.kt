package com.taigashinohara.amateurmusic.app

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.SongWithVersions
import com.taigashinohara.amateurmusic.playback.SleepTimer
import com.taigashinohara.amateurmusic.playback.versionToPlay
import com.taigashinohara.amateurmusic.ui.ShelfSort
import com.taigashinohara.amateurmusic.ui.Ui

/**
 * What the user can do TO a song or an inbox file, with the confirmation
 * dialogs that go with it: the long-press menu, share, star, delete /
 * discard (the app lets go of the file, never deletes it), unbundle, edit
 * title / lyrics / prompt, resolve an inbox file, copy text, the sort
 * picker and the sleep-timer picker. Library work runs on the io executor
 * and ends in a refresh.
 */
class SongActions(
    private val env: AppEnv,
    private val playback: PlaybackController,
    private val queue: QueueController,
    private val audition: AuditionController,
) {
    private val activity = env.activity
    private val state = env.state

    fun showSongMenu(songId: String) {
        val snap = state.snapshot ?: return
        val swv = snap.song(songId) ?: return
        val song = swv.song
        val only = swv.versions.singleOrNull()
        val starLabel = when {
            only == null -> "残すバージョンを選ぶ"
            only.starred -> "残す曲から外す"
            else -> "残す曲にする"
        }
        AlertDialog.Builder(activity)
            .setTitle(song.title)
            .setItems(arrayOf("次に再生", "あとで再生", starLabel, "共有")) { _, which ->
                when (which) {
                    0 -> queue.insertIntoQueue(songId, next = true)
                    1 -> queue.insertIntoQueue(songId, next = false)
                    2 -> if (only != null) toggleStar(only.id) else pickStarredVersions(swv)
                    3 -> shareSong(song, snap.versionToPlay(songId))
                }
            }
            .setNegativeButton("閉じる", null)
            .show().apply { styleDialogButtons() }
    }

    /** The player sheet's 「…」. */
    fun showSheetMenu(song: Song, version: SongVersion) {
        val crossfade = env.prefs().getBoolean("crossfade", false)
        val entries = listOf<Pair<String, () -> Unit>>(
            "編集" to { editSongText(song) },
            "共有" to { shareSong(song, version) },
            (if (crossfade) "クロスフェードをオフにする" else "クロスフェードをオンにする") to {
                // The service reads the pref live.
                env.prefs().edit().putBoolean("crossfade", !crossfade).apply()
            },
            "${version.label}を外す" to { confirmUnbundle(version) },
            "この曲を削除" to { confirmDeleteSong(song) },
        )
        AlertDialog.Builder(activity)
            .setTitle(song.title)
            .setItems(entries.map { it.first }.toTypedArray()) { _, which -> entries[which].second() }
            .setNegativeButton("閉じる", null)
            .show().apply { styleDialogButtons() }
    }

    /** An inbox file's 「…」. */
    fun showPendingMenu(item: PendingItem) {
        AlertDialog.Builder(activity)
            .setTitle(item.title.ifBlank { item.fileName })
            .setItems(arrayOf("破棄する")) { _, _ -> confirmDiscardPending(item) }
            .setNegativeButton("閉じる", null)
            .show().apply { styleDialogButtons() }
    }

    /** 「ほかの曲を選ぶ」 for an inbox file. */
    fun pickSong(onPicked: (songId: String) -> Unit) {
        val songs = state.snapshot?.songs?.map { it.song }?.sortedByDescending { it.createdAtMs } ?: return
        AlertDialog.Builder(activity)
            .setTitle("どの曲に足しますか")
            .setItems(songs.map { it.title }.toTypedArray()) { _, which -> onPicked(songs[which].id) }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    private fun shareSong(song: Song, version: SongVersion?) {
        try {
            val uri = version?.uri?.let { Uri.parse(it) }
            val intent = if (uri != null && uri.scheme == "content") {
                Intent(Intent.ACTION_SEND).apply {
                    type = "audio/*"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, song.title)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                val text = buildString {
                    append(song.title)
                    if (song.service.isNotBlank()) append(" (${song.service})")
                    if (song.lyrics.isNotBlank()) append("\n\n").append(song.lyrics)
                }
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, song.title)
                    putExtra(Intent.EXTRA_TEXT, text)
                }
            }
            activity.startActivity(Intent.createChooser(intent, "曲を共有"))
        } catch (_: Exception) {
            Toast.makeText(activity, "共有できるアプリが見つかりませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    // --- delete / discard ------------------------------------------

    fun confirmDeleteSong(song: Song) {
        AlertDialog.Builder(activity)
            .setTitle("この曲を削除しますか？")
            .setMessage(
                "「${song.title}」をアプリから外します。\n" +
                    "ファイルは端末に残りますが、このアプリでは二度と取り込みません。\n" +
                    "（安全のため、実ファイルの削除は行いません）"
            )
            .setPositiveButton("削除する") { _, _ ->
                // Only this song's versions leave the queue (the snapshot
                // that follows drives adoptSnapshot -> QueueController.purgeStaleItems):
                // if it is playing the player moves on to the next entry,
                // everything else stays queued.
                env.io.execute {
                    env.library.deleteSong(song.id)
                    env.mainHandler.post { if (!env.destroyed) env.screen.refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    fun confirmDiscardPending(item: PendingItem) {
        AlertDialog.Builder(activity)
            .setTitle("このファイルを破棄しますか？")
            .setMessage(
                "「${item.fileName}」をアプリから外します。\n" +
                    "ファイルは端末に残りますが、このアプリでは二度と取り込みません。\n" +
                    "（安全のため、実ファイルの削除は行いません）"
            )
            .setPositiveButton("破棄する") { _, _ ->
                if (audition.pendingId == item.id) audition.stop()
                env.io.execute {
                    env.library.discardPending(item.id)
                    env.mainHandler.post { if (!env.destroyed) env.screen.refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    /** Sort picker: a single-choice dialog from the shelf's sort row; the
     *  choice persists by enum name. */
    fun showSortDialog() {
        val sorts = ShelfSort.entries
        AlertDialog.Builder(activity)
            .setTitle("並び替え")
            .setSingleChoiceItems(
                sorts.map { it.label }.toTypedArray(),
                sorts.indexOf(state.sort),
            ) { dialog, which ->
                state.sort = sorts[which]
                env.prefs().edit().putString("shelfSort", state.sort.name).apply()
                dialog.dismiss()
                env.screen.render()
            }
            .setNegativeButton("閉じる", null)
            .show().apply { styleDialogButtons() }
    }

    fun toggleStar(versionId: String) {
        val starred = state.snapshot?.version(versionId)?.starred ?: return
        env.io.execute {
            env.library.setStarred(versionId, !starred)
            env.mainHandler.post { env.screen.refresh() }
        }
    }

    /** From the shelf a song with several versions has no "current" one to
     *  star, so the menu asks which (newest first, like the sheet). */
    private fun pickStarredVersions(swv: SongWithVersions) {
        val versions = swv.versions.asReversed()
        val checked = BooleanArray(versions.size) { versions[it].starred }
        AlertDialog.Builder(activity)
            .setTitle("残すバージョン")
            .setMultiChoiceItems(
                versions.map { "${it.label} ・ ${Ui.formatDuration(it.durationMs)}" }.toTypedArray(), checked,
            ) { _, which, on -> checked[which] = on }
            .setPositiveButton("保存") { _, _ ->
                val keep = versions.filterIndexed { i, _ -> checked[i] }.mapTo(HashSet()) { it.id }
                env.io.execute {
                    env.library.setStarredVersions(swv.song.id, keep)
                    env.mainHandler.post { if (!env.destroyed) env.screen.refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    fun showSleepTimerDialog() {
        val minutesList = SleepTimer.OPTIONS_MINUTES
        val labels = (minutesList.map { "${it}分" } + listOf("この曲の終わり", "オフ")).toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("スリープタイマー")
            .setItems(labels) { _, which ->
                val mode = when {
                    which < minutesList.size -> minutesList[which]
                    which == minutesList.size -> SleepTimer.END_OF_TRACK
                    else -> 0
                }
                playback.setSleepTimer(mode)
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    fun confirmUnbundle(version: SongVersion) {
        AlertDialog.Builder(activity)
            .setTitle("このバージョンを外しますか")
            .setMessage("「${version.fileName}」を棚から外して「入れる」に戻します。そこで束ね直したり、新しい曲にできます。")
            .setPositiveButton("外す") { _, _ ->
                // The version leaves the queue through the same purge as a
                // delete (only its own entry is removed).
                env.io.execute {
                    env.library.unbundleVersion(version.id)
                    env.mainHandler.post {
                        // Show where it landed: close the sheet (the
                        // version it showed is gone) and go to 入れる.
                        state.sheetOpen = false
                        state.tab = 1
                        env.screen.refresh()
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    fun editSongText(song: Song) {
        fun field(hint: String, value: String, lines: Int) = EditText(activity).apply {
            this.hint = hint
            setText(value)
            minLines = lines
        }
        // The title is edited here too; it goes through Library.renameSong
        // (baseKey stays, so bundling is untouched).
        val title = field("曲名", song.title, 1)
        val lyrics = field("歌詞", song.lyrics, 3)
        val prompt = field("プロンプト", song.prompt, 2)
        val service = field("サービス（例：Suno）", song.service, 1)
        val model = field("モデル（例：v4）", song.model, 1)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(activity, 16), 0, Ui.dp(activity, 16), 0)
            addView(title)
            addView(lyrics)
            addView(prompt)
            addView(service)
            addView(model)
        }
        val scroll = ScrollView(activity).apply { addView(box) }
        AlertDialog.Builder(activity)
            .setTitle("曲名・歌詞・プロンプトを編集")
            .setView(scroll)
            .setPositiveButton("保存") { _, _ ->
                env.io.execute {
                    env.library.renameSong(song.id, title.text.toString())
                    env.library.setSongText(
                        song.id,
                        lyrics.text.toString(),
                        prompt.text.toString(),
                        service.text.toString(),
                        model.text.toString(),
                    )
                    env.mainHandler.post { env.screen.refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    // ---------- inbox ----------

    fun editPendingText(item: PendingItem) {
        fun field(hint: String, value: String, lines: Int) = EditText(activity).apply {
            this.hint = hint
            setText(value)
            minLines = lines
        }
        val title = field("曲名", item.title, 1)
        val lyrics = field("歌詞", item.lyrics, 3)
        val prompt = field("プロンプト", item.prompt, 2)
        val service = field("サービス（例：Suno）", item.service, 1)
        val model = field("モデル（例：v4）", item.model, 1)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(activity, 16), 0, Ui.dp(activity, 16), 0)
            addView(title)
            addView(lyrics)
            addView(prompt)
            addView(service)
            addView(model)
        }
        val scroll = ScrollView(activity).apply { addView(box) }
        AlertDialog.Builder(activity)
            .setTitle("曲名・歌詞・プロンプトを入力")
            .setView(scroll)
            .setPositiveButton("保存") { _, _ ->
                env.io.execute {
                    env.library.setPendingText(
                        item.id,
                        lyrics.text.toString(),
                        prompt.text.toString(),
                        title = title.text.toString(),
                        service = service.text.toString(),
                        model = model.text.toString(),
                    )
                    env.mainHandler.post { env.screen.refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    fun resolvePending(item: PendingItem, targetSongId: String?) {
        if (audition.pendingId == item.id) audition.stop()
        env.io.execute {
            env.library.resolvePending(item.id, targetSongId)
            // Resolving a real file can be the moment the first real song
            // lands — the samples retire then too.
            env.library.retireSamplesIfRealSongsExist()
            env.mainHandler.post { env.screen.refresh() }
        }
    }

    fun copyText(label: String, text: String) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(activity, "${label}をコピーしました", Toast.LENGTH_SHORT).show()
    }
}
