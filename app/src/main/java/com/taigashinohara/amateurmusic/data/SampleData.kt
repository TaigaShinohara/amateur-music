package com.taigashinohara.amateurmusic.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.sin

/**
 * First-run sample library: real (tiny, generated) WAV files so every screen
 * — and real playback — can be checked even with no downloaded songs yet.
 * Sample songs are ordinary library rows; the user can ignore or outgrow them.
 */
object SampleData {

    /** Id prefixes marking the bundled first-run samples, so the library
     *  can retire exactly them (and nothing the user made) later. */
    const val SAMPLE_SONG_PREFIX = "song-sample-"
    const val SAMPLE_PENDING_PREFIX = "pen-sample-"

    fun seedIfEmpty(context: Context, library: Library) {
        if (!library.isEmpty()) return
        val dir = File(context.filesDir, "samples").apply { mkdirs() }
        val now = System.currentTimeMillis()
        val day = 86_400_000L

        fun tone(name: String, freq: Double, seconds: Int): File {
            val f = File(dir, name)
            if (!f.exists()) writeWav(f, freq, seconds)
            return f
        }

        val rainV1 = tone("sample_ame_v1.wav", 392.0, 12)
        val rainV2 = tone("sample_ame_v2.wav", 440.0, 14)
        val station = tone("sample_eki.wav", 523.25, 10)
        val night = tone("sample_yoru.wav", 329.63, 16)

        library.addSongWithVersion(
            Song(
                id = "song-sample-ame",
                title = "雨の日のテーマ（サンプル）",
                baseKey = "雨の日のテーマ（サンプル）",
                createdAtMs = now - day,
                lyrics = "雨音のリズムにのせて\n帰り道を歩く\n傘の下、小さな世界",
                prompt = "lo-fi, 雨音, チル, 女性ボーカル, ゆったり",
                service = "Suno",
                model = "v4（サンプル表記）",
            ),
            SongVersion("ver-sample-ame-1", "song-sample-ame", "v1", rainV1.toURI().toString(), rainV1.name, 12_000, "wav"),
        )
        library.addSongWithVersion(
            Song("song-sample-ame", "雨の日のテーマ（サンプル）", "雨の日のテーマ（サンプル）", now - day),
            SongVersion("ver-sample-ame-2", "song-sample-ame", "v2", rainV2.toURI().toString(), rainV2.name, 14_000, "wav"),
        )
        // Keep the lyrics/prompt on the song row (second add replaced nothing:
        // upsert above used the full row first; re-apply text fields).
        library.setSongText(
            "song-sample-ame",
            "雨音のリズムにのせて\n帰り道を歩く\n傘の下、小さな世界",
            "lo-fi, 雨音, チル, 女性ボーカル, ゆったり",
            "Suno",
            "v4（サンプル表記）",
        )
        library.addSongWithVersion(
            Song(
                id = "song-sample-eki",
                title = "駅前モーニング（サンプル）",
                baseKey = "駅前モーニング（サンプル）",
                createdAtMs = now - 2 * day,
                starred = true,
                lyrics = "改札を抜けたら朝の光",
                prompt = "j-pop, 朝, 爽やか, ピアノ",
                service = "Suno",
                model = "v4（サンプル表記）",
            ),
            SongVersion("ver-sample-eki-1", "song-sample-eki", "v1", station.toURI().toString(), station.name, 10_000, "wav"),
        )
        library.setSongText(
            "song-sample-eki",
            "改札を抜けたら朝の光",
            "j-pop, 朝, 爽やか, ピアノ",
            "Suno",
            "v4（サンプル表記）",
        )
        library.addPending(
            PendingItem(
                id = "pen-sample-yoru",
                uri = night.toURI().toString(),
                fileName = "audio_20251201_night.wav",
                durationMs = 16_000,
                dateMs = now - 3_600_000L,
            )
        )
        library.saveResume("song-sample-ame", "ver-sample-ame-1", 5_000)
    }

    private fun writeWav(file: File, freq: Double, seconds: Int) {
        val sampleRate = 22050
        val total = sampleRate * seconds
        FileOutputStream(file).use { out ->
            // 44-byte WAV header (PCM 16-bit mono).
            val byteRate = sampleRate * 2
            val dataSize = total * 2
            val header = ByteArray(44)
            fun putInt(off: Int, v: Int) {
                for (i in 0..3) header[off + i] = (v shr (8 * i)).toByte()
            }
            fun putShort(off: Int, v: Int) {
                header[off] = v.toByte(); header[off + 1] = (v shr 8).toByte()
            }
            "RIFF".toByteArray().copyInto(header, 0)
            putInt(4, 36 + dataSize)
            "WAVE".toByteArray().copyInto(header, 8)
            "fmt ".toByteArray().copyInto(header, 12)
            putInt(16, 16); putShort(20, 1); putShort(22, 1)
            putInt(24, sampleRate); putInt(28, byteRate); putShort(32, 2); putShort(34, 16)
            "data".toByteArray().copyInto(header, 36)
            putInt(40, dataSize)
            out.write(header)
            val buf = ByteArray(4096)
            var written = 0
            var i = 0
            while (i < total) {
                var n = 0
                while (n + 1 < buf.size && i < total) {
                    val t = i.toDouble() / sampleRate
                    val envelope = 0.6 + 0.4 * sin(2 * PI * 0.25 * t)
                    val v = (sin(2 * PI * freq * t) * 0.35 * envelope * Short.MAX_VALUE).toInt()
                    buf[n] = v.toByte(); buf[n + 1] = (v shr 8).toByte()
                    n += 2; i++
                }
                out.write(buf, 0, n)
                written += n
            }
            check(written == dataSize)
        }
    }
}
