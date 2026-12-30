package com.almog.spotifytablet.lyrics.mobile.animation

import kotlin.math.abs

// Even with 65,536 pixels per em (including motion boost and letter multiplier),
// neither residual lift can change a 1px Float coordinate in either direction.
// Compare to the last *published* frame so small changes never accumulate unseen.
private fun noLift(y: Float) = 1f - abs(y) * 65536f == 1f

internal fun samePausedPaint(painted: List<LineAnimState>, next: List<LineAnimState>): Boolean {
    if (painted.size != next.size) return false
    for (i in next.indices) {
        val old = painted[i]
        val line = next[i]
        if (old == line) continue
        if (old.wordStates.size != line.wordStates.size || old.copy(wordStates = line.wordStates) != line) return false
        for (j in line.wordStates.indices) {
            val a = old.wordStates[j]
            val b = line.wordStates[j]
            if (a == b) continue
            if (a.yOffset != b.yOffset && !(noLift(a.yOffset) && noLift(b.yOffset))) return false
            if (a.letterStates.size != b.letterStates.size ||
                a.copy(yOffset = b.yOffset, letterStates = b.letterStates) != b) return false
            for (k in b.letterStates.indices) {
                val x = a.letterStates[k]
                val y = b.letterStates[k]
                if (x == y) continue
                if (!noLift(x.yOffset) || !noLift(y.yOffset) || x.copy(yOffset = y.yOffset) != y) return false
            }
        }
    }
    return true
}
