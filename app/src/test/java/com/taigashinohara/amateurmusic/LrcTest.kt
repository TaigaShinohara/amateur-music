package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.playback.Lrc
import com.taigashinohara.amateurmusic.playback.LrcLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** LRC parsing + current-line lookup (baseline check #36, v0.9.0). */
class LrcTest {

    @Test
    fun plainLyricsAreNotLrc() {
        assertNull(Lrc.parse("ただの歌詞\n二行目"))
        assertNull(Lrc.parse(""))
    }

    @Test
    fun stampsParseToMillisAndSort() {
        val lines = Lrc.parse(
            """
            [ti:タイトル]
            [00:10.50]にぎょうめ
            [00:05.00]いちぎょうめ
            [01:02]さんぎょうめ
            """.trimIndent()
        )!!
        // Metadata line dropped; the rest sorted by stamp.
        assertEquals(
            listOf(
                LrcLine(5_000, "いちぎょうめ"),
                LrcLine(10_500, "にぎょうめ"),
                LrcLine(62_000, "さんぎょうめ"),
            ),
            lines,
        )
    }

    @Test
    fun fractionDigitsAreDecimal() {
        // ".5" = 500ms, ".05" = 50ms, ".123" = 123ms.
        val lines = Lrc.parse("[00:01.5]a\n[00:02.05]b\n[00:03.123]c")!!
        assertEquals(listOf(1_500L, 2_050L, 3_123L), lines.map { it.timeMs })
    }

    @Test
    fun multiStampLineProducesOneEntryPerStamp() {
        val lines = Lrc.parse("[00:01.00][00:30.00]くりかえし")!!
        assertEquals(
            listOf(LrcLine(1_000, "くりかえし"), LrcLine(30_000, "くりかえし")),
            lines,
        )
    }

    @Test
    fun lineIndexAtFindsTheSungLine() {
        val lines = Lrc.parse("[00:05.00]a\n[00:10.00]b\n[00:20.00]c")!!
        assertEquals(-1, Lrc.lineIndexAt(lines, 0))
        assertEquals(-1, Lrc.lineIndexAt(lines, 4_999))
        assertEquals(0, Lrc.lineIndexAt(lines, 5_000))
        assertEquals(1, Lrc.lineIndexAt(lines, 19_999))
        assertEquals(2, Lrc.lineIndexAt(lines, 60_000))
    }
}
