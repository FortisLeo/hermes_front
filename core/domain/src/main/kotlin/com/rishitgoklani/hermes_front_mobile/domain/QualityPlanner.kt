package com.rishitgoklani.hermes_front_mobile.domain

/** Picks the highest JPEG quality whose output fits the budget (descending candidates); falls back to the lowest. */
object QualityPlanner {
    inline fun pick(maxBytes: Int, candidates: List<Int> = listOf(85, 75, 65, 55, 45, 35, 25), sizeAt: (Int) -> Int): Int =
        candidates.firstOrNull { sizeAt(it) <= maxBytes } ?: candidates.last()

    /** Longest-side scale factor (<=1) to bring an image down to [targetLongSide]. */
    fun scaleFor(width: Int, height: Int, targetLongSide: Int): Float {
        val longest = maxOf(width, height)
        return if (longest <= targetLongSide || longest <= 0) 1f else targetLongSide.toFloat() / longest
    }

    /**
     * The largest power-of-two decode subsample (BitmapFactory inSampleSize) that keeps the long side at or above [targetLongSide],
     * so a 50 MP camera frame is never decoded at full size only to be scaled down to a 1024 px JPEG. 1 means full size.
     */
    fun sampleSize(width: Int, height: Int, targetLongSide: Int): Int {
        val longest = maxOf(width, height)
        if (longest <= 0 || targetLongSide <= 0) return 1
        var s = 1
        while (longest / (s * 2) >= targetLongSide) s *= 2
        return s
    }
}
