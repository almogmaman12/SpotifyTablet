package com.almog.spotifytablet.lyrics.mobile.animation

import com.almog.spotifytablet.lyrics.mobile.models.Line

/**
 * Exact timing-state memoization. A line can only change state at one of its
 * start/end boundaries, so between boundaries the immutable state list is reused.
 * Handles overlaps, unsorted lines, backwards seeks and zero-duration lines.
 */
internal class TimelineStateCache {
    private var document: List<Line>? = null
    private var boundaries = LongArray(0)
    private var bucket = -1
    private var cached: List<ElementState> = emptyList()

    fun clear() {
        document = null
        boundaries = LongArray(0)
        bucket = -1
        cached = emptyList()
    }

    fun states(lines: List<Line>, t: Double): List<ElementState> {
        if (document !== lines) {
            document = lines
            boundaries = lines.flatMap { listOf(it.startMs, it.endMs) }.distinct().sorted().toLongArray()
            bucket = -1
        }
        var lo = 0
        var hi = boundaries.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (boundaries[mid].toDouble() <= t) lo = mid + 1 else hi = mid
        }
        if (bucket == lo && !t.isNaN()) return cached
        bucket = if (t.isNaN()) -1 else lo
        cached = lines.map {
            when {
                t < it.startMs -> ElementState.NotSung
                t >= it.endMs -> ElementState.Sung
                else -> ElementState.Active
            }
        }
        return cached
    }
}
