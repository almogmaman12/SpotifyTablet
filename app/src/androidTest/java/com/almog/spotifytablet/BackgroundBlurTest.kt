package com.almog.spotifytablet

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackgroundBlurTest {
    @Test fun exactInputCachePreservesPixelsLumaAndEarlierCrossfade() {
        val originalEdge = BackgroundBlur.vignettePct
        val cover = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        cover.eraseColor(Color.CYAN)
        for (i in 0..70) for (j in 0..70) cover.setPixel(i, j, Color.BLUE)
        try {
            BackgroundBlur.trimMemory()
            BackgroundBlur.vignettePct = 35
            val first = BackgroundBlur.renderResult(cover, 640, 400, 64f)
            val saved = first.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            val same = BackgroundBlur.renderResult(cover.copy(Bitmap.Config.ARGB_8888, false), 640, 400, 64f)
            assertSame(first.bitmap, same.bitmap)
            assertEquals(first.luma, same.luma, 0f)
            assertNotSame(first.bitmap, BackgroundBlur.render(cover, 640, 400, 63.9f))
            val rotated = BackgroundBlur.render(cover, 400, 640, 63.9f)
            assertEquals(50, rotated.width)
            assertEquals(80, rotated.height)
            BackgroundBlur.vignettePct = 0
            val flat = BackgroundBlur.render(cover, 400, 640, 63.9f)
            assertFalse(rotated.sameAs(flat))
            cover.eraseColor(Color.RED)
            val changed = BackgroundBlur.render(cover, 400, 640, 63.9f)
            assertFalse(flat.sameAs(changed))
            assertTrue(first.bitmap.sameAs(saved))
            changed.eraseColor(Color.WHITE)
            val repaired = BackgroundBlur.render(cover, 400, 640, 63.9f)
            assertNotSame(changed, repaired)
            repaired.recycle()
            assertFalse(BackgroundBlur.render(cover, 400, 640, 63.9f).isRecycled)
        } finally {
            BackgroundBlur.vignettePct = originalEdge
            BackgroundBlur.trimMemory()
        }
    }
}
