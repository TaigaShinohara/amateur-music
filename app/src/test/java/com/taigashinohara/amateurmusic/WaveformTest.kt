package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.data.WavWaveform
import com.taigashinohara.amateurmusic.data.Waveform
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The waveform on screen is the file's own loudness, not decoration. */
class WaveformTest {

    /** A WAV whose first half is at [quiet] and second half at [loud]. */
    private fun wav(
        bits: Int, code: Int = 1, frames: Int = 400_000, quiet: Double = 0.1, loud: Double = 0.8,
        dataSize: Int? = null, extraChunk: Boolean = false,
    ): ByteArray {
        val width = bits / 8
        val b = ByteBuffer.allocate(64 + frames * width).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(0).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(code.toShort()).putShort(1)
            .putInt(22_050).putInt(22_050 * width).putShort(width.toShort()).putShort(bits.toShort())
        // An odd-sized chunk is padded to an even length.
        if (extraChunk) b.put("LIST".toByteArray()).putInt(3).put(ByteArray(4))
        b.put("data".toByteArray()).putInt(dataSize ?: (frames * width))
        for (i in 0 until frames) {
            val v = (if (i < frames / 2) quiet else loud) * (if (i % 2 == 0) 1 else -1)
            when {
                code == 3 -> b.putFloat(v.toFloat())
                bits == 8 -> b.put((v * 127 + 128).toInt().toByte())
                bits == 16 -> b.putShort((v * 32_767).toInt().toShort())
                bits == 24 -> (v * 8_388_607).toInt().let {
                    b.put(it.toByte()).put((it shr 8).toByte()).put((it shr 16).toByte())
                }
                else -> b.putInt((v * Int.MAX_VALUE).toInt())
            }
        }
        return b.array().copyOf(b.position())
    }

    private fun read(bytes: ByteArray) = WavWaveform.read(ByteArrayInputStream(bytes))

    private fun assertQuietThenLoud(name: String, w: Waveform?) {
        assertNotNull(name, w)
        val bars = w!!.bars(4)
        assertEquals("$name quiet half", 0.125f, bars[0], 0.01f)
        assertEquals("$name loud half", 1f, bars[3], 0.01f)
    }

    @Test
    fun readsEveryPcmWidth() {
        for (bits in listOf(8, 16, 24, 32)) assertQuietThenLoud("$bits-bit", read(wav(bits)))
        assertQuietThenLoud("float", read(wav(32, code = 3)))
        assertQuietThenLoud("with an extra chunk", read(wav(16, extraChunk = true)))
    }

    @Test
    fun recordingThatWasCutOffIsReadToItsEnd() {
        assertQuietThenLoud("size 0", read(wav(16, dataSize = 0)))
        assertQuietThenLoud("size unknown", read(wav(16, dataSize = -1)))
    }

    @Test
    fun otherFilesAreNotGuessedAt() {
        assertNull(read(ByteArray(0)))
        assertNull(read("ID3 not a wav file at all".toByteArray()))
        assertNull("compressed WAV", read(wav(16, code = 0x55)))
        assertNull("no audio", read(wav(16, frames = 0)))
    }

    @Test
    fun silenceStaysFlat() {
        val w = read(wav(16, quiet = 0.0, loud = 0.0))!!
        assertTrue(w.levels.all { it == 0f })
        assertTrue(w.tileBars().toSet().size == 1)
    }

    @Test
    fun shortFileStillFillsEveryBar() {
        val w = read(wav(16, frames = 3_000, quiet = 0.5, loud = 0.5))!!
        assertEquals(Waveform.BUCKETS, w.levels.size)
        assertTrue(w.bars(70).all { it > 0.9f })
    }
}
