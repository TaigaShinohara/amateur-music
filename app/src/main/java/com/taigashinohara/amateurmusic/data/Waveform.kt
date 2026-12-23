package com.taigashinohara.amateurmusic.data

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * How loud one audio file is from start to end: [BUCKETS] values, each 0..1
 * relative to the file's own loudest part. This is what every waveform in
 * the app is drawn from, so a song always has the same shape everywhere.
 */
class Waveform(val levels: FloatArray) {

    /** [count] bars covering the whole file (the mean of each stretch). */
    fun bars(count: Int): FloatArray = resample(levels, count)

    /**
     * A few bars for a small tile. Mastered songs are loud from end to end,
     * so a plain average would give every tile the same flat row; stretching
     * between this file's own quietest and loudest stretch keeps the shapes
     * tellable apart.
     */
    fun tileBars(count: Int = TILE_BARS): FloatArray {
        val b = bars(count)
        val lo = b.min()
        val hi = b.max()
        if (hi - lo < 0.02f) return FloatArray(count) { 0.5f }
        return FloatArray(count) { TILE_FLOOR + (1f - TILE_FLOOR) * (b[it] - lo) / (hi - lo) }
    }

    companion object {
        const val BUCKETS = 160
        const val TILE_BARS = 7
        private const val TILE_FLOOR = 0.2f

        /** Mean of each of [count] equal stretches of [src]; a stretch
         *  shorter than one source value takes the value it falls on. */
        fun resample(src: FloatArray, count: Int): FloatArray {
            if (src.isEmpty()) return FloatArray(count)
            return FloatArray(count) { i ->
                val from = (i.toLong() * src.size / count).toInt()
                val to = ((i + 1L) * src.size / count).toInt().coerceAtLeast(from + 1)
                var sum = 0f
                for (k in from until to) sum += src[k]
                sum / (to - from)
            }
        }
    }
}

/** Collects PCM samples into short windows, then folds them into a
 *  [Waveform]. The file's length does not have to be known beforehand (the
 *  duration in a file's metadata is often a guess). */
class LoudnessMeter {
    private var windows = FloatArray(1024)
    private var count = 0
    private var sum = 0.0
    private var inWindow = 0

    /** One sample, -1..1. Channels may simply be interleaved. */
    fun add(sample: Float) {
        sum += (sample * sample).toDouble()
        if (++inWindow == WINDOW) flush()
    }

    private fun flush() {
        if (count == windows.size) windows = windows.copyOf(count * 2)
        windows[count++] = sqrt(sum / inWindow).toFloat()
        sum = 0.0
        inWindow = 0
    }

    /** Null when no audio came in at all. */
    fun finish(): Waveform? {
        if (inWindow > 0) flush()
        if (count == 0) return null
        val levels = Waveform.resample(windows.copyOf(count), Waveform.BUCKETS)
        val max = levels.max()
        if (max > 0f) for (i in levels.indices) levels[i] = levels[i] / max
        return Waveform(levels)
    }

    private companion object {
        const val WINDOW = 2048
    }
}

/** Reads PCM WAV files directly: 8 / 16 / 24 / 32-bit and float, any number
 *  of channels. Returns null for anything that is not such a file. */
object WavWaveform {
    fun read(input: InputStream): Waveform? {
        val s = BufferedInputStream(input, 1 shl 16)
        try {
            if (tag(s) != "RIFF") return null
            skip(s, 4)
            if (tag(s) != "WAVE") return null
            var float = false
            var bits = 0
            while (true) {
                val id = tag(s)
                val size = int32(s).toLong() and 0xFFFFFFFFL
                if (id == "data") {
                    if (bits !in setOf(8, 16, 24, 32) || (float && bits != 32)) return null
                    return samples(s, size, bits / 8, float)
                }
                if (id == "fmt ") {
                    val fmt = bytes(s, size.toInt().coerceIn(16, 64))
                    var code = int16(fmt, 0)
                    bits = int16(fmt, 14)
                    // WAVE_FORMAT_EXTENSIBLE carries the real code further in.
                    if (code == 0xFFFE && fmt.size >= 26) code = int16(fmt, 24)
                    if (code != 1 && code != 3) return null
                    float = code == 3
                    skip(s, size - fmt.size + (size and 1L))
                } else {
                    skip(s, size + (size and 1L))
                }
            }
        } catch (_: EOFException) {
            return null
        }
    }

    private fun samples(s: InputStream, size: Long, width: Int, float: Boolean): Waveform? {
        val meter = LoudnessMeter()
        val buf = ByteArray(width * 16_384)
        // Recorders that were cut off leave 0 or 0xFFFFFFFF here: read to the end.
        var left = if (size == 0L) Long.MAX_VALUE else size
        while (left >= width) {
            var n = 0
            val want = minOf(left, buf.size.toLong()).toInt()
            while (n < want) {
                val r = s.read(buf, n, want - n)
                if (r < 0) break
                n += r
            }
            var i = 0
            while (i + width <= n) {
                meter.add(
                    when (width) {
                        1 -> ((buf[i].toInt() and 0xFF) - 128) / 128f
                        2 -> int16(buf, i).toShort() / 32_768f
                        3 -> (
                            (buf[i].toInt() and 0xFF shl 8) or
                                (buf[i + 1].toInt() and 0xFF shl 16) or
                                (buf[i + 2].toInt() shl 24)
                            ) / 2_147_483_648f
                        else -> {
                            val v = int16(buf, i) or (int16(buf, i + 2) shl 16)
                            if (float) Float.fromBits(v).takeIf { it.isFinite() } ?: 0f
                            else v / 2_147_483_648f
                        }
                    },
                )
                i += width
            }
            if (n < want) break
            left -= n
        }
        return meter.finish()
    }

    private fun bytes(s: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var at = 0
        while (at < n) {
            val r = s.read(b, at, n - at)
            if (r < 0) throw EOFException()
            at += r
        }
        return b
    }

    private fun skip(s: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val k = s.skip(left)
            if (k > 0) left -= k else if (s.read() < 0) throw EOFException() else left--
        }
    }

    private fun tag(s: InputStream): String = String(bytes(s, 4), Charsets.US_ASCII)

    private fun int32(s: InputStream): Int {
        val b = bytes(s, 4)
        return int16(b, 0) or (int16(b, 2) shl 16)
    }

    private fun int16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or (b[at + 1].toInt() and 0xFF shl 8)
}

/**
 * Waveforms on disk. Reading a whole song takes a second or more, so each
 * file is measured once and the result (one byte per bucket) is kept in the
 * cache directory; the system may drop it, and then it is measured again.
 * Every function here belongs on a background thread and is safe to fail:
 * null means "no waveform", and the screen shows a flat line.
 */
object Waveforms {
    /** A decoder that produces nothing for this long is given up on. Slow is
     *  fine: long songs on a busy phone take their time. */
    private const val STALL_TIMEOUT_MS = 20_000L

    private fun file(context: Context, uri: String): File {
        val name = MessageDigest.getInstance("SHA-1").digest(uri.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(File(context.applicationContext.cacheDir, "waveform"), name)
    }

    /** What is already on disk for [uri]; never measures. */
    fun cached(context: Context, uri: String): Waveform? = try {
        file(context, uri).takeIf { it.exists() }?.readBytes()
            ?.takeIf { it.size == Waveform.BUCKETS }
            ?.let { b -> Waveform(FloatArray(b.size) { (b[it].toInt() and 0xFF) / 255f }) }
    } catch (_: Exception) {
        null
    }

    fun load(context: Context, uri: String): Waveform? {
        cached(context, uri)?.let { return it }
        val wave = measure(context, Uri.parse(uri)) ?: return null
        try {
            val f = file(context, uri)
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeBytes(ByteArray(wave.levels.size) { (wave.levels[it] * 255f).toInt().toByte() })
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (_: Exception) {
            // Not cached; the measured result is still good for this session.
        }
        return wave
    }

    private fun measure(context: Context, uri: Uri): Waveform? {
        val wav = try {
            open(context, uri)?.use { WavWaveform.read(it) }
        } catch (_: Exception) {
            null
        }
        return wav ?: decode(context, uri)
    }

    private fun open(context: Context, uri: Uri): InputStream? =
        if (uri.scheme == "file") uri.path?.let { File(it).inputStream() }
        else context.contentResolver.openInputStream(uri)

    /** Compressed formats (mp3, m4a, flac, ogg…) through the platform decoder. */
    private fun decode(context: Context, uri: Uri): Waveform? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            val meter = LoudnessMeter()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var float = false
            var lastOutput = System.nanoTime()
            while (System.nanoTime() - lastOutput < STALL_TIMEOUT_MS * 1_000_000L) {
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(10_000L)
                    if (i >= 0) {
                        val n = extractor.readSampleData(c.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            c.queueInputBuffer(i, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 10_000L)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    lastOutput = System.nanoTime()
                    c.getOutputBuffer(o)?.let { feed(it, info, float, meter) }
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return meter.finish()
                }
            }
            return null
        } catch (_: Exception) {
            return null
        } finally {
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            extractor.release()
        }
    }

    private fun feed(buf: ByteBuffer, info: MediaCodec.BufferInfo, float: Boolean, meter: LoudnessMeter) {
        buf.position(info.offset).limit(info.offset + info.size)
        val b = buf.slice().order(ByteOrder.nativeOrder())
        if (float) {
            val f = b.asFloatBuffer()
            while (f.hasRemaining()) meter.add(f.get())
        } else {
            val s = b.asShortBuffer()
            while (s.hasRemaining()) meter.add(s.get() / 32_768f)
        }
    }
}
