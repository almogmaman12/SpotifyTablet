package com.almog.spotifytablet.lyrics

import com.almog.spotifytablet.lyrics.mobile.animation.LyricsAnimator
import com.almog.spotifytablet.lyrics.mobile.models.Line
import com.almog.spotifytablet.lyrics.mobile.models.LyricsType
import kotlinx.coroutines.CoroutineScope
import kotlin.coroutines.EmptyCoroutineContext
import org.junit.Assert.*
import org.junit.Test

class LyricsPerformanceRegressionTest {
    @Test fun staticLyricsReuseExactlyTheSameAnimationStates() {
        val animator = LyricsAnimator(CoroutineScope(EmptyCoroutineContext))
        val lines = List(100) { Line(words = emptyList(), startMs = it * 1000L) }
        val first = animator.animate(lines, 0, 0.016f, lyricsType = LyricsType.Static)
        repeat(500) { frame ->
            assertSame(first, animator.animate(lines, frame * 16L, 0.016f, lyricsType = LyricsType.Static))
        }
        assertEquals(lines.size, first.size)
        val other = lines.take(10)
        assertEquals(10, animator.animate(other, 0, 0.016f, lyricsType = LyricsType.Static).size)
        animator.reset()
        val reset = animator.animate(lines, 0, 0.016f, lyricsType = LyricsType.Static)
        assertEquals(first, reset)
        assertNotSame(first, reset)
    }
}
