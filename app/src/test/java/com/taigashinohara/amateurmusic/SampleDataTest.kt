package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibraryStore
import com.taigashinohara.amateurmusic.data.SampleData
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SampleDataTest {

    private fun samples(file: File): IntArray {
        val b = file.readBytes()
        return IntArray((b.size - 44) / 2) { i ->
            (b[44 + 2 * i].toInt() and 0xff) or (b[45 + 2 * i].toInt() shl 8)
        }
    }

    /** The first launch may be killed while the samples are being written. */
    @Test
    fun aSampleCutShortIsWrittenAgain() {
        val context = RuntimeEnvironment.getApplication()
        val cut = File(File(context.filesDir, "samples").apply { mkdirs() }, "sample_ame_v1.wav")
        cut.writeBytes(ByteArray(1_000))
        SampleData.seedIfEmpty(context, Library(LibraryStore.inMemory()))
        assertEquals(SampleData.wavBytes(12), cut.length())
    }

    /** Audible throughout, never clipped, silent at both ends. */
    @Test
    fun theSampleIsACleanTone() {
        val file = File.createTempFile("sample", ".wav")
        SampleData.writeWav(file, 440.0, 14)
        val s = samples(file)
        assertEquals(14 * 22050, s.size)
        assertEquals(0, s.first())
        assertTrue("fades out", abs(s.last()) < 10)
        assertTrue("not clipped", s.all { abs(it) < Short.MAX_VALUE.toInt() })
        for (second in 0 until 14) {
            val peak = (second * 22050 until (second + 1) * 22050).maxOf { abs(s[it]) }
            assertTrue("second $second is audible (peak $peak)", peak > 1_000)
        }
    }
}
