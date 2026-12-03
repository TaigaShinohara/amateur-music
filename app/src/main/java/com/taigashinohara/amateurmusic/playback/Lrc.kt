package com.taigashinohara.amateurmusic.playback

/** One timed lyric line from an LRC document. */
data class LrcLine(val timeMs: Long, val text: String)

/**
 * LRC (timed lyrics) support (baseline check #36, v0.9.0).
 *
 * Pasted lyrics normally carry no timing, and then there is nothing to
 * sync to — the sheet keeps showing them as static text. But when the
 * pasted lyrics ARE an LRC document (lines stamped `[mm:ss.xx]`), the
 * sheet can follow playback: highlight the current line and keep it in
 * view. [parse] returns null when the text has no timestamps at all, so
 * the caller can fall back to the static rendering; a document with at
 * least one stamp is treated as LRC and unstamped lines are dropped
 * (they are usually metadata like [ti:...] or credits).
 *
 * Pure JVM so the parsing rules are unit-testable.
 */
object Lrc {

    private val STAMP = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")

    fun parse(lyrics: String): List<LrcLine>? {
        val out = mutableListOf<LrcLine>()
        for (raw in lyrics.lineSequence()) {
            val stamps = STAMP.findAll(raw).toList()
            if (stamps.isEmpty()) continue
            val text = raw.replace(STAMP, "").trim()
            for (m in stamps) {
                val minutes = m.groupValues[1].toLong()
                val seconds = m.groupValues[2].toLong()
                // Fraction digits are decimal: ".5" = 500ms, ".05" = 50ms,
                // ".123" = 123ms. Pad right to 3 digits, then truncate.
                val frac = m.groupValues[3]
                val fracMs = if (frac.isEmpty()) 0L
                else (frac + "000").substring(0, 3).toLong()
                out += LrcLine((minutes * 60 + seconds) * 1000 + fracMs, text)
            }
        }
        if (out.isEmpty()) return null
        return out.sortedBy { it.timeMs }
    }

    /**
     * Index of the line that is current at [positionMs]: the last line
     * whose stamp has been reached, or -1 before the first line.
     */
    fun lineIndexAt(lines: List<LrcLine>, positionMs: Long): Int {
        var idx = -1
        for ((i, line) in lines.withIndex()) {
            if (line.timeMs <= positionMs) idx = i else break
        }
        return idx
    }
}
