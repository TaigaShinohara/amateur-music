package com.taigashinohara.amateurmusic.app

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.taigashinohara.amateurmusic.data.MediaStoreScanner
import com.taigashinohara.amateurmusic.data.ScannedFile
import com.taigashinohara.amateurmusic.ui.Ui
import java.io.File
import java.util.UUID

/**
 * Getting songs in (and the library out): the audio permission and its
 * onboarding, the Downloads / MediaStore scan, files picked by hand, and
 * the library backup file (書き出し / 読み込み).
 */
class ImportController(private val env: AppEnv) {
    private val activity = env.activity
    private var lastHasAudioPermission = false

    private val permissionLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        env.prefs().edit()
            .putBoolean("permissionAsked", true)
            .putBoolean("permissionSystemRequested", true)
            .apply()
        lastHasAudioPermission = granted
        if (granted) scanAndRefresh()
        env.screen.refresh()
    }

    private val openDocumentLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importPickedAudioUri(uri)
    }

    private val exportLauncher = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) exportLibraryTo(uri) }

    private val importLibraryLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) confirmImportLibrary(uri) }

    /** A download or a media-scanner pass fires onChange many times in a
     *  row; each used to start a full scan. Bursts collapse into one scan
     *  that runs once the changes have settled. */
    private val scanDebounced = Runnable { if (!env.destroyed) scanAndRefresh() }

    private val mediaObserver = object : ContentObserver(env.mainHandler) {
        override fun onChange(selfChange: Boolean) {
            env.mainHandler.removeCallbacks(scanDebounced)
            env.mainHandler.postDelayed(scanDebounced, SCAN_DEBOUNCE_MS)
        }
    }

    /** First scan, and from now on a scan whenever the media store changes. */
    fun start() {
        lastHasAudioPermission = hasAudioPermission()
        try {
            activity.contentResolver.registerContentObserver(
                MediaStoreScanner.audioCollection, true, mediaObserver,
            )
        } catch (_: Exception) {
            // Observer is a nicety; the on-start scan still runs.
        }
        scanAndRefresh()
    }

    fun stop() {
        try {
            activity.contentResolver.unregisterContentObserver(mediaObserver)
        } catch (_: Exception) {
        }
    }

    /** Coming back from the system settings with the permission granted
     *  starts the scan right away. */
    fun onResume() {
        val nowGranted = hasAudioPermission()
        if (nowGranted && !lastHasAudioPermission) {
            lastHasAudioPermission = true
            scanAndRefresh()
        } else {
            lastHasAudioPermission = nowGranted
        }
    }

    fun scanAndRefresh() {
        if (!hasAudioPermission()) {
            env.screen.refresh()
            return
        }
        env.io.execute {
            val scan = MediaStoreScanner.scan(activity)
            // Housekeeping only after a scan that actually succeeded: an
            // empty list from a failed query must never read as "all the
            // files are gone". Vanished files are dropped (or re-pointed
            // at a same-named scanned file) BEFORE importing, so a restore
            // onto a new device keeps lyrics/stars instead of duplicating.
            if (scan.complete) {
                val plan = env.library.planScanCleanup(scan.files) { uri ->
                    MediaStoreScanner.probe(activity, uri)
                }
                env.library.applyScanCleanup(plan)
            }
            if (scan.files.isNotEmpty()) env.library.importScanned(scan.files)
            // Once real songs exist, the first-run samples retire.
            env.library.retireSamplesIfRealSongsExist()
            val snap = env.library.snapshot()
            env.mainHandler.post { env.screen.adoptSnapshot(snap) }
        }
    }

    private fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(activity, audioPermission()) == PackageManager.PERMISSION_GRANTED

    // ---------- permission / onboarding ----------

    fun onPermissionAllow() {
        val systemRequested = env.prefs().getBoolean("permissionSystemRequested", false)
        if (!systemRequested || activity.shouldShowRequestPermissionRationale(audioPermission())) {
            permissionLauncher.launch(audioPermission())
        } else {
            showPermissionSettingsGuidanceDialog()
        }
    }

    fun onPermissionLater() {
        env.prefs().edit().putBoolean("permissionAsked", true).apply()
        env.screen.render()
    }

    private fun showPermissionSettingsGuidanceDialog() {
        AlertDialog.Builder(activity)
            .setTitle("取り込みの許可")
            .setMessage("取り込みの許可は端末の設定から有効にできます。「設定を開く」からアプリの許可を開いてください。")
            .setPositiveButton("設定を開く") { _, _ ->
                try {
                    activity.startActivity(
                        Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$activity.packageName"),
                        )
                    )
                } catch (_: Exception) {
                    // Settings deep link unavailable; the shelf row remains.
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    /** Gear on the shelf: shows privacy note, permission status/recovery,
     *  manual file import (ACTION_OPEN_DOCUMENT), and ignored-song recovery. */
    fun onPermissionSettings() {
        env.io.execute {
            val ignored = env.library.ignoredCount()
            env.mainHandler.post {
                if (env.destroyed) return@post
                val granted = hasAudioPermission()
                val box = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(
                        Ui.dp(activity, 20), Ui.dp(activity, 12),
                        Ui.dp(activity, 20), Ui.dp(activity, 4),
                    )
                }
                val statusText = if (granted) {
                    "自動取り込みは有効です（Download / Recordings / Music）"
                } else {
                    "自動取り込みは止まっています"
                }
                box.addView(Ui.text(activity, statusText, Ui.TYPE_SUB, Ui.TEXT, bold = true))
                box.addView(Ui.text(activity, "端末内のみ保存・外部送信なし", Ui.TYPE_CAPTION, Ui.MUTED).apply {
                    setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 14))
                })
                var dialogRef: AlertDialog? = null
                if (!granted) {
                    box.addView(Ui.primaryButton(activity, "自動取り込みを許可する") {
                        dialogRef?.dismiss()
                        onPermissionAllow()
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = Ui.dp(activity, 10) })
                }
                box.addView(Ui.secondaryButton(activity, "ファイルを選んで追加") {
                    dialogRef?.dismiss()
                    try {
                        openDocumentLauncher.launch(arrayOf("audio/*"))
                    } catch (_: Exception) {
                        Toast.makeText(activity, "ファイル選択画面を開けませんでした", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = Ui.dp(activity, 10) })
                box.addView(Ui.secondaryButton(activity, "ライブラリを書き出す（バックアップ）") {
                    dialogRef?.dismiss()
                    try {
                        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.JAPAN)
                            .format(java.util.Date())
                        exportLauncher.launch("amateur-library-$stamp.json")
                    } catch (_: Exception) {
                        Toast.makeText(activity, "保存先の選択画面を開けませんでした", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = Ui.dp(activity, 10) })
                box.addView(Ui.secondaryButton(activity, "ライブラリを読み込む（置き換え）") {
                    dialogRef?.dismiss()
                    try {
                        importLibraryLauncher.launch(
                            arrayOf("application/json", "text/plain", "application/octet-stream"),
                        )
                    } catch (_: Exception) {
                        Toast.makeText(activity, "ファイル選択画面を開けませんでした", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = Ui.dp(activity, 10) })
                if (ignored > 0) {
                    box.addView(Ui.secondaryButton(activity, "削除・破棄した曲を再取り込み（${ignored}件）") {
                        dialogRef?.dismiss()
                        env.io.execute {
                            val cleared = env.library.clearIgnored()
                            env.mainHandler.post {
                                if (!env.destroyed) {
                                    Toast.makeText(
                                        activity,
                                        "${cleared}件の再取り込みを有効にしました",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                    scanAndRefresh()
                                }
                            }
                        }
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ))
                }
                dialogRef = AlertDialog.Builder(activity)
                    .setTitle("取り込みの設定")
                    .setView(box)
                    .setNegativeButton("閉じる", null)
                    .show().apply { styleDialogButtons() }
            }
        }
    }

    // ---------- library backup file (書き出し / 読み込み) ----------

    /** Writes the whole library (songs, lyrics, prompts, stars, versions,
     *  resume, history) as one JSON file the user chose. Audio files are
     *  not included — only references to them. */
    private fun exportLibraryTo(uri: Uri) {
        env.io.execute {
            val ok = try {
                val text = env.library.exportJson()
                activity.contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(text.toByteArray(Charsets.UTF_8))
                } != null
            } catch (e: Exception) {
                Log.w(TAG, "library export failed", e)
                false
            }
            env.mainHandler.post {
                if (env.destroyed) return@post
                Toast.makeText(
                    activity,
                    if (ok) "ライブラリを書き出しました" else "書き出せませんでした",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun confirmImportLibrary(uri: Uri) {
        AlertDialog.Builder(activity)
            .setTitle("ライブラリを読み込みますか？")
            .setMessage(
                "いまの棚（曲・歌詞・プロンプト・★・続き）を、選んだファイルの内容に置き換えます。\n" +
                    "置き換え前の内容はアプリ内に1つだけ控えを残します。"
            )
            .setPositiveButton("読み込む") { _, _ -> importLibraryFrom(uri) }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    private fun importLibraryFrom(uri: Uri) {
        env.io.execute {
            val ok = try {
                val text = activity.contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(Charsets.UTF_8)
                }
                text != null && env.library.importJson(text)
            } catch (e: Exception) {
                Log.w(TAG, "library import failed", e)
                false
            }
            env.mainHandler.post {
                if (env.destroyed) return@post
                Toast.makeText(
                    activity,
                    if (ok) "ライブラリを読み込みました" else "読み込めませんでした（ライブラリのファイルではありません）",
                    Toast.LENGTH_LONG,
                ).show()
                if (ok) env.screen.refresh()
            }
        }
    }

    private fun importPickedAudioUri(uri: Uri) {
        env.io.execute {
            val fileName = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}.mp3"
            var resolvedUri = uri.toString()
            val persisted = try {
                activity.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                true
            } catch (_: Exception) {
                false
            }
            if (!persisted) {
                // Fallback: copy into app-private storage so playback stays
                // valid even after the temporary SAF grant expires.
                try {
                    val dir = File(activity.filesDir, "imported").apply { mkdirs() }
                    val safeName = fileName.replace(Regex("[^A-Za-z0-9._\\-\\p{L}]"), "_")
                    val dest = File(dir, "${UUID.randomUUID()}_$safeName")
                    activity.contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (dest.exists() && dest.length() > 0L) {
                        resolvedUri = Uri.fromFile(dest).toString()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to copy picked audio file", e)
                }
            }
            val durationMs = extractDurationMs(Uri.parse(resolvedUri))
            val scanned = ScannedFile(
                uri = resolvedUri,
                fileName = fileName,
                titleMeta = null,
                durationMs = durationMs,
                dateMs = System.currentTimeMillis(),
            )
            val result = env.library.importScanned(listOf(scanned))
            env.library.retireSamplesIfRealSongsExist()
            env.mainHandler.post {
                if (!env.destroyed) {
                    val msg = if (result.addedSongs + result.addedVersions + result.addedPending > 0) {
                        "「$fileName」を取り込みました"
                    } else {
                        "「$fileName」はすでに取り込まれています"
                    }
                    Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                    env.screen.refresh()
                }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    private fun extractDurationMs(uri: Uri): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(activity, uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }


    private companion object {
        const val TAG = "AmateurPlayback"

        /** MediaStore change bursts settle for this long before one scan. */
        const val SCAN_DEBOUNCE_MS = 1_500L
    }
}
