package com.taigashinohara.amateurmusic.data

object ImageSampling {
    /** Smallest power-of-two inSampleSize that brings the longer edge to
     *  at most [maxEdgePx]; 1 when the image already fits (or is unknown). */
    fun sampleSizeFor(width: Int, height: Int, maxEdgePx: Int): Int {
        val longest = maxOf(width, height)
        if (longest <= 0 || maxEdgePx <= 0) return 1
        var sample = 1
        while (longest / (sample * 2) >= maxEdgePx) sample *= 2
        return sample
    }
}
