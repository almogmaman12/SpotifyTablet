package com.almog.spotifytablet.lyrics

import com.almog.spotifytablet.lyrics.mobile.animation.*
import org.junit.Assert.*
import org.junit.Test

class LineSnapshotCacheTest {
    @Test fun unchangedLineRetainsSnapshotButEveryChangedVisualFieldInvalidatesIt() {
        val cache = LineSnapshotCache()
        cache.prepare(1)
        val words = emptyList<WordAnimState>()
        fun snapshot(opacity: Float = 1f, blur: Float = 0f, scale: Float = 1f,
                     active: Boolean = false, gradient: Float = -20f, glow: Float = 0f,
                     presence: Float = 1f, lit: Float = 0f, groupScale: Float = 1f,
                     state: ElementState = ElementState.NotSung) =
            cache.state(0, opacity, blur, scale, active, words, false, false,
                gradient, glow, false, state, presence, lit, groupScale)
        val first = snapshot()
        assertSame(first, snapshot())
        assertNotSame(first, snapshot(opacity = .5f))
        assertNotEquals(first, snapshot(blur = 3f))
        assertNotEquals(first, snapshot(scale = 1.05f))
        assertNotEquals(first, snapshot(active = true))
        assertNotEquals(first, snapshot(gradient = 20f))
        assertNotEquals(first, snapshot(glow = .2f))
        assertNotEquals(first, snapshot(presence = .5f))
        assertNotEquals(first, snapshot(lit = .4f))
        assertNotEquals(first, snapshot(groupScale = .9f))
        assertNotEquals(first, snapshot(state = ElementState.Sung))
        cache.clear()
        cache.prepare(1)
        assertEquals(first, snapshot())
        assertNotSame(first, snapshot())
    }
}
