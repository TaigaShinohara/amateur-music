package com.taigashinohara.amateurmusic.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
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
    const val SAMPLE_VERSION_PREFIX = "ver-sample-"

    /** The sample rows' dates are relative to this clock. Production uses
     *  the wall clock; tests pin it so screenshots do not depend on the
     *  day they run. */
    @Volatile
    var clock: () -> Long = { System.currentTimeMillis() }

    fun seedIfEmpty(context: Context, library: Library) {
        if (!library.isEmpty()) return
        val dir = File(context.filesDir, "samples").apply { mkdirs() }
        val now = clock()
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

    private fun writeWav(file: File, rootFreq: Double, seconds: Int) {
        val sampleRate = 22050
        val total = sampleRate * seconds
        // Gentle lo-fi electric-piano chord progression (4 chords, 2s each)
        // transposed relative to rootFreq (dropped an octave for warmth).
        val base = rootFreq * 0.5
        val chordSemitones = arrayOf(
            intArrayOf(0, 4, 7, 11),   // Imaj7
            intArrayOf(9, 12, 16, 19), // vi7
            intArrayOf(5, 9, 12, 16),  // IVmaj7
            intArrayOf(7, 11, 14, 17), // V7
        )
        val chordFreqs = Array(chordSemitones.size) { c ->
            DoubleArray(4) { n -> base * 2.0.pow(chordSemitones[c][n] / 12.0) }
        }
        val chordDur = 2.0
        val stagger = 0.085 // soft arpeggio strum between chord tones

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
            val totalSec = seconds.toDouble()
            while (i < total) {
                var n = 0
                while (n + 1 < buf.size && i < total) {
                    val t = i.toDouble() / sampleRate
                    val chordIdx = ((t / chordDur).toInt()) % chordFreqs.size
                    val localT = t - (t / chordDur).toInt() * chordDur
                    val freqs = chordFreqs[chordIdx]
                    var sample = 0.0
                    for (k in 0..3) {
                        val nt = localT - k * stagger
                        if (nt > 0.0) {
                            // Soft attack (25ms) + warm Rhodes-like decay.
                            val attack = (nt / 0.025).coerceAtMost(1.0)
                            val decay = exp(-nt * 1.45)
                            val env = attack * decay
                            val phase = 2.0 * PI * freqs[k] * nt
                            // Fundamental + gentle 2nd harmonic for warmth.
                            val tone = sin(phase) + 0.22 * sin(2.0 * phase) * exp(-nt * 2.5)
                            sample += tone * env * 0.22
                        }
                    }
                    // Smooth fade-in and fade-out at track boundaries (no clicks).
                    val fadeIn = (t / 0.15).coerceAtMost(1.0)
                    val fadeOut = ((totalSec - t) / 0.4).coerceIn(0.0, 1.0)
                    val v = (sample * fadeIn * fadeOut * Short.MAX_VALUE)
                        .toInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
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
