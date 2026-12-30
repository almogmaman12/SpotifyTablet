package com.almog.spotifytablet.lyrics.mobile.canvas

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/**
 * The cover's accent color for the lyrics: the sung part of the active line and its glow lean towards it
 * (0 means plain white, exactly as before). It is Compose state, so the canvas redraws when it changes.
 * Stored as a plain ARGB Int so Java can set it.
 */
object LyricsTheme {
    var accentArgb: Int by mutableStateOf(0)

    /** The second singer's color (a duet's guest), picked from the cover to differ from [accentArgb]. 0 = none. */
    var accent2Argb: Int by mutableStateOf(0)

    /** Settings: duet lines of the second singer use [accent2Argb]. */
    var singerColors: Boolean by mutableStateOf(true)

    /** Settings: the chorus (repeated lines) grows bigger while it is sung. */
    var chorusMode: Boolean by mutableStateOf(true)

    /** Settings: the thin bar beside the line being sung. */
    var activeBar: Boolean by mutableStateOf(true)

    /**
     * Settings: how much the line being sung stands out from the rest, in percent (0 is the original look). It makes the sung and
     * coming lines dimmer, the active words fully bright, and puts a soft dark halo behind the active words.
     */
    var contrastPct: Int by mutableStateOf(60)

    fun dimFactor(): Float = 1f - 0.25f * contrastPct / 100f
    fun sungFactor(): Float = 1f - 0.35f * contrastPct / 100f
    fun activeBoost(): Float = 1f + 0.18f * contrastPct / 100f

    /** Settings (experimental): the line that becomes active drops in from slightly above and settles with a small overshoot. */
    var lineLanding: Boolean by mutableStateOf(false)

    /** Settings (experimental): held words stretch a little wider while they are held. */
    var noteStretch: Boolean by mutableStateOf(false)

    /** Settings: sung lines drift upward and blur more as they fall behind. */
    var fallAway: Boolean by mutableStateOf(true)

    /** Settings: how much the active line grows, in percent (0 to 8). */
    var lineGrowPct: Int by mutableStateOf(4)

    /** Settings: how much the chorus grows at most, in percent (4 to 25). */
    var chorusGrowPct: Int by mutableStateOf(16)

    /** Settings: how strongly the sung text leans to the accent, in percent (0 to 100; 55 is the original strength). */
    var tintPct: Int by mutableStateOf(55)

    /** Set by the renderer for the line it is drawing now: true when that line belongs to the second singer. */
    @JvmField var drawingSecond: Boolean = false

    /** True while the line being sung belongs to a chorus (set by the renderer, read now and then by the activity). */
    @JvmField @Volatile var chorusNow: Boolean = false

    // Color.lerp converts through Oklab. All fragments of one voice use the same two
    // conversions until a cover, color-journey step or tint setting changes.
    private class Ink(val accent: Int, tint: Int) {
        val text = if (accent == 0) Color.White else lerp(Color.White, Color(accent), tint / 100f)
        val glow = if (accent == 0) Color.White else lerp(Color.White, Color(accent), (0.8f * tint / 55f).coerceIn(0f, 1f))
    }
    private val lead by derivedStateOf { Ink(accentArgb, tintPct) }
    private val guest by derivedStateOf { Ink(accent2Argb, tintPct) }
    private fun current() = if (drawingSecond && singerColors && accent2Argb != 0) guest else lead

    /** The sung text: white with a clear tint of the accent, so it stays easy to read on the dark background. */
    fun text(strength: Float = 1f): Color {
        if (strength <= 0f) return Color.White
        val ink = current()
        if (strength >= 1f || ink.accent == 0) return ink.text
        return lerp(Color.White, Color(ink.accent), (tintPct / 100f) * strength)
    }

    /** The glow around the active words. */
    fun glow(): Color = current().glow
}
