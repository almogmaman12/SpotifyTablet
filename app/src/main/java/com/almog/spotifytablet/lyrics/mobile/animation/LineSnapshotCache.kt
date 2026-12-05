package com.almog.spotifytablet.lyrics.mobile.animation

/**
 * Reuses exact immutable line snapshots for unchanged lines. The renderer still receives all
 * lines, including off-screen overlaps and settling springs; no motion or precision is removed.
 */
internal class LineSnapshotCache {
    private var snapshots = arrayOfNulls<LineAnimState>(0)
    fun prepare(size: Int) { if (snapshots.size != size) snapshots = arrayOfNulls(size) }
    fun clear() { snapshots = arrayOfNulls(0) }

    private fun same(a: Float, b: Float) = a.toBits() == b.toBits()

    fun state(
        index: Int, opacity: Float, blur: Float, scale: Float, isActive: Boolean,
        wordStates: List<WordAnimState>, isBackground: Boolean, isSongwriter: Boolean,
        lineGradientPercent: Float = -20f, lineGlow: Float = 0f,
        suppressShadows: Boolean = false, state: ElementState = ElementState.NotSung,
        presence: Float = 1f, lit: Float = 0f, groupScale: Float = 1f,
    ): LineAnimState {
        val old = snapshots[index]
        if (old != null && same(old.opacity, opacity) && same(old.blur, blur) &&
            same(old.scale, scale) && old.isActive == isActive &&
            old.wordStates === wordStates && old.isBackground == isBackground &&
            old.isSongwriter == isSongwriter && same(old.lineGradientPercent, lineGradientPercent) &&
            same(old.lineGlow, lineGlow) && old.suppressShadows == suppressShadows &&
            old.state == state && same(old.presence, presence) && same(old.lit, lit) &&
            same(old.groupScale, groupScale)) return old
        return LineAnimState(opacity, blur, scale, isActive, wordStates, isBackground,
            isSongwriter, lineGradientPercent, lineGlow, suppressShadows, state,
            presence, lit, groupScale).also { snapshots[index] = it }
    }
}
