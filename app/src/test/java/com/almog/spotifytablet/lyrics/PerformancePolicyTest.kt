package com.almog.spotifytablet.lyrics

import com.almog.spotifytablet.PerformancePolicy
import com.almog.spotifytablet.lyrics.mobile.animation.ElementState
import com.almog.spotifytablet.lyrics.mobile.animation.TimelineStateCache
import com.almog.spotifytablet.lyrics.mobile.models.Line
import org.junit.Assert.*
import org.junit.Test

class PerformancePolicyTest {
    @Test fun exactTimelineStatesMatchOriginalIncludingSeeks() {
        val lines = listOf(
            Line(emptyList(), 100, 900),
            Line(emptyList(), 0, 300),
            Line(emptyList(), 300, 300),
            Line(emptyList(), 800, 1700),
            Line(emptyList(), 2200, 2000)
        )
        val cache = TimelineStateCache()
        val times = (-20..2400).map { it.toDouble() } + (2400 downTo 0 step 13).map { it.toDouble() }
        for (time in times) {
            val expected = lines.map { when {
                time < it.startMs -> ElementState.NotSung
                time >= it.endMs -> ElementState.Sung
                else -> ElementState.Active
            } }
            assertEquals(expected, cache.states(lines, time))
        }
        assertSame(cache.states(lines, 400.0), cache.states(lines, 401.0))
        assertEquals(1, cache.states(lines.take(1), 400.0).size)
    }

    @Test fun idleAndPressurePoliciesPreserveNormalQuality() {
        assertEquals(5, PerformancePolicy.prefetchDepth(5, false, 0))
        assertEquals(1, PerformancePolicy.prefetchDepth(5, true, 0))
        assertEquals(1, PerformancePolicy.prefetchDepth(5, false, 2))
        assertEquals(0, PerformancePolicy.prefetchDepth(0, true, 2))
        assertTrue(PerformancePolicy.canSleep(true, false, false, false))
        assertFalse(PerformancePolicy.canSleep(false, false, false, false))
        assertFalse(PerformancePolicy.canSleep(true, true, false, false))
        assertFalse(PerformancePolicy.canSleep(true, false, true, false))
    }
}
