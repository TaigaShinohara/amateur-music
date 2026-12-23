package com.taigashinohara.amateurmusic.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.cos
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

        val rainV1 = File(dir, "sample_ame_v1.wav")
        val rainV2 = File(dir, "sample_ame_v2.wav")
        val station = File(dir, "sample_eki.wav")
        val night = File(dir, "sample_yoru.wav")
        // The shelf waits for all four: written side by side, one per core.
        listOf(
            Triple(rainV1, 392.0, 12),
            Triple(rainV2, 440.0, 14),
            Triple(station, 523.25, 10),
            Triple(night, 329.63, 16),
        ).parallelStream().forEach { (file, freq, seconds) ->
            // A wrong length is a file cut short by the app dying mid-write.
            if (file.length() != wavBytes(seconds)) writeWav(file, freq, seconds)
        }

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

    private const val SAMPLE_RATE = 22050
    private const val HEADER_BYTES = 44

    internal fun wavBytes(seconds: Int): Long = HEADER_BYTES + 2L * SAMPLE_RATE * seconds

    /**
     * Adds one note to [out], starting [delaySec] into it: soft attack
     * (25ms), warm Rhodes-like decay, and a gentle 2nd harmonic.
     *
     * The first launch waits for these files, and runs this before ART has
     * compiled it, so every operation per sample counts. No sin/exp: the
     * phase advances by rotating (sin, cos) and the decays by a constant
     * factor, which gives the same samples from multiplications alone.
     */
    private fun addNote(out: DoubleArray, freq: Double, delaySec: Double) {
        val first = (delaySec * SAMPLE_RATE).toInt() + 1
        val start = first.toDouble() / SAMPLE_RATE - delaySec
        val step = 2.0 * PI * freq / SAMPLE_RATE
        val stepSin = sin(step)
        val stepCos = cos(step)
        var s = sin(2.0 * PI * freq * start)
        var c = cos(2.0 * PI * freq * start)
        var decay = 0.22 * exp(-start * 1.45)
        val decayStep = exp(-1.45 / SAMPLE_RATE)
        var harmonic = 0.22 * exp(-start * 2.5)
        val harmonicStep = exp(-2.5 / SAMPLE_RATE)
        val attackEnd = first + (0.025 * SAMPLE_RATE).toInt() + 1
        for (i in first until out.size) {
            // sin(2x) = 2 sin(x) cos(x)
            var v = (s + harmonic * 2.0 * s * c) * decay
            if (i < attackEnd) {
                v *= minOf(1.0, (start + (i - first).toDouble() / SAMPLE_RATE) / 0.025)
            }
            out[i] += v
            val nextS = s * stepCos + c * stepSin
            c = c * stepCos - s * stepSin
            s = nextS
            decay *= decayStep
            harmonic *= harmonicStep
        }
    }

    internal fun writeWav(file: File, rootFreq: Double, seconds: Int) {
        val sampleRate = SAMPLE_RATE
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
        val chordSamples = 2 * sampleRate
        val stagger = 0.085 // soft arpeggio strum between chord tones

        FileOutputStream(file).use { out ->
            // 44-byte WAV header (PCM 16-bit mono).
            val byteRate = sampleRate * 2
            val dataSize = total * 2
            val header = ByteArray(HEADER_BYTES)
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
            // The progression repeats: each chord is computed once.
            val chords = chordFreqs.map { freqs ->
                DoubleArray(chordSamples).also { chord ->
                    freqs.forEachIndexed { k, freq -> addNote(chord, freq, k * stagger) }
                }
            }
            val chordPcm = chords.map { chord ->
                ByteArray(chordSamples * 2).also { pcm ->
                    for (j in 0 until chordSamples) putSample(pcm, j, chord[j])
                }
            }
            val fadeInEnd = (0.15 * sampleRate).toInt() + 1
            val fadeOutStart = total - (0.4 * sampleRate).toInt() - 1
            for (from in 0 until total step chordSamples) {
                val index = (from / chordSamples) % chords.size
                val count = minOf(chordSamples, total - from)
                var pcm = chordPcm[index]
                if (from < fadeInEnd || from + count > fadeOutStart) {
                    // Smooth fade-in and fade-out at track boundaries (no clicks).
                    pcm = pcm.copyOf()
                    for (j in 0 until count) {
                        val at = from + j
                        if (at in fadeInEnd until fadeOutStart) continue
                        val fadeIn = minOf(1.0, at.toDouble() / sampleRate / 0.15)
                        val fadeOut = minOf(1.0, (total - at).toDouble() / sampleRate / 0.4)
                        putSample(pcm, j, chords[index][j] * fadeIn * fadeOut)
                    }
                }
                out.write(pcm, 0, count * 2)
            }
        }
    }

    /** Writes [value] (-1..1) as the [index]th 16-bit little-endian sample. */
    private fun putSample(pcm: ByteArray, index: Int, value: Double) {
        val v = (value * Short.MAX_VALUE).toInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        pcm[2 * index] = v.toByte()
        pcm[2 * index + 1] = (v shr 8).toByte()
    }
}
