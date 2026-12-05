package com.almog.spotifytablet.lyrics

import com.almog.spotifytablet.lyrics.mobile.canvas.ScrollPolicyController
import com.almog.spotifytablet.lyrics.mobile.canvas.ScrollTargetCache
import com.almog.spotifytablet.lyrics.mobile.models.Line
import com.almog.spotifytablet.lyrics.mobile.models.LineRole
import org.junit.Assert.assertEquals
import org.junit.Test

class ScrollTargetCacheTest {
    @Test fun matchesOriginalAtEveryMillisecondIncludingOverlapsAndReverseSeeks() {
        val lines = listOf(
            Line(emptyList(), 0, 1000),
            Line(emptyList(), 600, 2100, role = LineRole.BACKGROUND),
            Line(emptyList(), 1800, 3000),
            Line(emptyList(), 3100, 4800, role = LineRole.INTERLUDE),
            Line(emptyList(), 4900, 6200),
            Line(emptyList(), 5000, 5400, role = LineRole.BACKGROUND),
            Line(emptyList(), 6000, 6800)
        )
        val cache = ScrollTargetCache()
        for (t in (-100L..7000L)) {
            assertEquals(ScrollPolicyController.selectTargetIndex(lines, t), cache.target(lines, t))
        }
        for (t in 7000L downTo -100L step 11L) {
            assertEquals(ScrollPolicyController.selectTargetIndex(lines, t), cache.target(lines, t))
        }
        val replacement = lines.drop(3)
        assertEquals(ScrollPolicyController.selectTargetIndex(replacement, 4900), cache.target(replacement, 4900))
        cache.clear()
        assertEquals(ScrollPolicyController.selectTargetIndex(lines, 4300), cache.target(lines, 4300))
    }
}
