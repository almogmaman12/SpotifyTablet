package com.almog.spotifytablet.lyrics

import com.almog.spotifytablet.lyrics.mobile.animation.LyricsAnimator
import com.almog.spotifytablet.lyrics.mobile.animation.LineAnimState
import com.almog.spotifytablet.lyrics.mobile.animation.backgroundLeads
import com.almog.spotifytablet.lyrics.mobile.models.Letter
import com.almog.spotifytablet.lyrics.mobile.models.Line
import com.almog.spotifytablet.lyrics.mobile.models.LineRole
import com.almog.spotifytablet.lyrics.mobile.models.LyricsType
import com.almog.spotifytablet.lyrics.mobile.models.Word
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext

/** Locks down the mobile animator's sequential spring outputs, using explicit frame deltas. */
class AnimationParityTest {
    // Compose transitions are launched separately; keep them suspended so no wall clock is read.
    private val suspendedDispatcher = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
    }

    private fun document(): List<Line> = listOf(
        Line(listOf(
            Word("held", 100, 2100, isLetterGroup = true, letters = listOf(
                Letter("h", 100, 700), Letter("e", 700, 1400), Letter("ld", 1400, 2100))),
            Word("short", 2100, 2450)
        ), 100, 2500),
        Line(listOf(Word("background", 900, 1800), Word("echo", 1800, 2400)),
            900, 2400, role = LineRole.BACKGROUND),
        Line(listOf(Word("next", 2300, 2900)), 2300, 3000)
    )

    @Test fun firstMatchingLeadEvenForUnsortedAndMissingGroups() {
        val seed = document().first()
        val lines = listOf(
            seed.copy(role = LineRole.BACKGROUND, groupId = 9),
            seed.copy(role = LineRole.INTERLUDE, groupId = 9),
            seed.copy(groupId = 9), seed.copy(groupId = 9),
            seed.copy(role = LineRole.BACKGROUND, groupId = 9),
            seed.copy(role = LineRole.BACKGROUND),
            seed.copy(role = LineRole.BACKGROUND, groupId = 10)
        )
        assertArrayEquals(intArrayOf(2,-1,-1,-1,2,-1,-1), backgroundLeads(lines))
    }

    @Test fun settledRowsRespectBlurScrollSeekAndLyricsTypeChanges() {
        val animator = LyricsAnimator(CoroutineScope(Job() + suspendedDispatcher))
        val lines = List(30) { index ->
            val t = 1000L * index
            Line(listOf(Word("test", t, t + 900)), t, t + 900)
        }
        val start = animator.animate(lines, 200, .016f)
        val steady = animator.animate(lines, 300, .016f)
        assertTrue(start.last() === steady.last())
        assertTrue(steady.last().blur > 0)
        val scrolled = animator.animate(lines, 400, .016f, suppressBlur = true)
        assertTrue(scrolled.all { it.blur == 0f })
        assertEquals(start.last(), animator.animate(lines, 500, .016f).last())
        assertTrue(animator.animate(lines, 600, .016f, lyricsType = LyricsType.Line).last().wordStates.isEmpty())
        assertEquals(start.last(), animator.animate(lines, 700, .016f).last())
        assertTrue(animator.animate(lines, 29200, .016f).last().isActive)
        val back = animator.animate(lines, 200, .016f)
        assertTrue(!back.last().isActive)
        assertEquals(start.last().wordStates, back.last().wordStates)
        animator.reset()
        assertEquals(start, animator.animate(lines, 200, .016f))
    }

    @Test fun seekAfterSwitchingTimingModesClearsRememberedWipe() {
        val animator = LyricsAnimator(CoroutineScope(Job() + suspendedDispatcher))
        val lines = document()
        animator.animate(lines, 0L, .016f)
        animator.animate(lines, 1400L, .016f)
        animator.animate(lines, 3500L, .016f, lyricsType = LyricsType.Line)
        animator.animate(lines, 0L, .016f)
        val next = animator.animate(lines, 0L, .016f)
        assertEquals(-20f, next.first().lineGradientPercent, 0f)
        assertEquals(0f, next.first().lineGlow, 0f)
    }

    @Test fun sequentialSpringBaseline() {
        val animator = LyricsAnimator(CoroutineScope(Job() + suspendedDispatcher))
        val digest = MessageDigest.getInstance("SHA-256")
        fun int(value: Int) { repeat(4) { digest.update((value ushr (it * 8)).toByte()) } }
        fun float(value: Float) = int(value.toRawBits())
        fun record(states: List<LineAnimState>) {
            int(states.size)
            states.forEach { line ->
                int(line.state.ordinal); int(if (line.isActive) 1 else 0)
                float(line.lineGradientPercent); float(line.lineGlow)
                int(line.wordStates.size)
                line.wordStates.forEach { word ->
                    int(word.state.ordinal); int(if (word.isLetterGroup) 1 else 0)
                    float(word.scale); float(word.yOffset); float(word.glow); float(word.gradientPosition)
                    int(word.letterStates.size)
                    word.letterStates.forEach { letter ->
                        float(letter.scale); float(letter.yOffset); float(letter.glow); float(letter.gradientPosition)
                    }
                }
            }
        }
        val lines = document()
        // Forward, concurrent background, paused frames, backward and forward seeks, repeated frame.
        val frames = listOf(0L to 0f, 100L to .016f, 450L to .016f, 950L to .016f,
            1400L to .016f, 1400L to 0f, 1400L to .016f, 2200L to .033f,
            2450L to .016f, 2850L to .016f, 500L to .016f, 2600L to .016f,
            2600L to .016f)
        frames.forEach { (time, dt) -> record(animator.animate(lines, time, dt)) }
        // Same-shaped replacement document exercises cache invalidation by identity.
        val replacement = document().map { it.copy(words = it.words.map { word -> word.copy(text = word.text + "!") }) }
        listOf(950L, 1800L, 2500L).forEach { record(animator.animate(replacement, it, .016f)) }
        // Whole-line mode drives the separate line glow spring.
        val lineAnimator = LyricsAnimator(CoroutineScope(Job() + suspendedDispatcher))
        listOf(0L, 100L, 600L, 950L, 1400L, 2400L, 2900L, 500L).forEach {
            record(lineAnimator.animate(lines, it, .016f, lyricsType = LyricsType.Line))
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertEquals("mobile animator baseline", "b286f1d2ef0a557216b000c9a08cc914a66e49bf451c2a90aa7cce7671152b9a", actual)
    }
}
