package com.almog.spotifytablet.lyrics

import com.almog.spotifytablet.lyrics.mobile.animation.*
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PausedPaintTest {
    private val letter = LetterAnimState(0.6f, 1f, 0f, 0.5f)
    private val word = WordAnimState(1f, 0f, 0.3f, 0.1f, ElementState.Active,
        isLetterGroup = true, letterStates = listOf(letter))
    private val row = LineAnimState(1f, 0f, 1f, true, listOf(word), false, false)
    private fun same(w: WordAnimState) = samePausedPaint(listOf(row), listOf(row.copy(wordStates = listOf(w))))

    @Test fun skipOnlyUnpaintableResidualLifts() {
        assertTrue(same(word.copy(yOffset = 1e-28f, letterStates = listOf(letter.copy(yOffset = -1e-22f)))))
        for (offset in listOf(1e-12f, -1e-12f, 0.000001f, -0.2f, Float.NaN)) {
            assertFalse(same(word.copy(yOffset = offset)))
            assertFalse(same(word.copy(letterStates = listOf(letter.copy(yOffset = offset)))))
        }
    }

    @Test fun redrawEveryChangeToWipeGlowScalePresenceOrLayout() {
        assertFalse(same(word.copy(gradientPosition = Math.nextUp(word.gradientPosition))))
        assertFalse(same(word.copy(scale = Math.nextUp(word.scale))))
        assertFalse(same(word.copy(letterStates = listOf(letter.copy(glow = Math.nextUp(letter.glow))))))
        assertFalse(same(word.copy(letterStates = emptyList())))
        assertFalse(samePausedPaint(listOf(row), listOf(row.copy(presence = 0.99f))))
        assertFalse(samePausedPaint(listOf(row), listOf(row.copy(wordStates = emptyList()))))
        assertFalse(samePausedPaint(emptyList(), listOf(row)))
    }
}
