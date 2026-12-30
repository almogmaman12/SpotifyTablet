package com.almog.spotifytablet

import android.content.Intent
import android.os.Handler
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.almog.spotifytablet.lyrics.bridge.LocalLyricsRenderingEnabled
import com.almog.spotifytablet.lyrics.model.LyricLine
import com.almog.spotifytablet.lyrics.model.LyricTrack
import com.almog.spotifytablet.lyrics.model.WordSync
import com.almog.spotifytablet.lyrics.ui.NativeLyricsContent
import com.almog.spotifytablet.lyrics.viewmodel.LyricsUiState
import com.almog.spotifytablet.lyrics.viewmodel.PlaybackAnchor
import com.almog.spotifytablet.lyrics.web.SpicyWebLyricsContent
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** On-device renderers fed by a test clock. Seek/scroll callbacks never leave this test. */
@RunWith(AndroidJUnit4::class)
class RendererVisibilityTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun main(body: () -> Unit) = inst.runOnMainSync(body)
    private val track = LyricTrack(true, List(24) { i ->
        val t = i * 2000L
        LyricLine(t, t + 2000, listOf(WordSync("Row", t, t + 800, true),
            WordSync("$i", t + 800, t + 2000, false)), "Row $i")
    }, "Test")

    private fun state(t: Long, playing: Boolean) = LyricsUiState(track, t, (t / 2000).toInt(),
        PlaybackAnchor(t, SystemClock.elapsedRealtime(), playing))

    private fun web(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) web(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun js(root: View, code: String): String? {
        val latch = CountDownLatch(1)
        var result: String? = null
        main {
            val page = web(root)
            if (page == null) latch.countDown()
            else page.evaluateJavascript(code) { result = it; latch.countDown() }
        }
        assertTrue("WebView callback timed out", latch.await(5, TimeUnit.SECONDS))
        return result
    }

    private fun eventually(label: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ready()) return
            SystemClock.sleep(100)
        }
        fail(label)
    }

    @Test fun hiddenPageSleepsAndWakesAtLatestSeek() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("renderers") == "true")
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val created = ActivityLifecycleCallback { a, stage ->
            if (a is MainActivity && stage == Stage.CREATED) {
                val field = MainActivity::class.java.getDeclaredField("handler").apply { isAccessible = true }
                (field.get(a) as Handler).removeCallbacksAndMessages(null)
            }
        }
        monitor.addLifecycleCallback(created)
        val activity = try {
            inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        } finally { monitor.removeLifecycleCallback(created) }
        val visible = mutableStateOf(true)
        val useWeb = mutableStateOf(false)
        val ui = mutableStateOf(state(2200, true))
        val seeks = AtomicLong(-1)
        val scrolls = AtomicInteger()
        val draws = AtomicInteger()
        lateinit var pane: ComposeView
        try {
            main {
                pane = ComposeView(activity)
                pane.setContent {
                    CompositionLocalProvider(LocalLyricsRenderingEnabled provides visible.value) {
                        if (useWeb.value) SpicyWebLyricsContent(ui.value, onLineClicked = { seeks.set(it) },
                            onUserScrollStateChanged = { if (it) scrolls.incrementAndGet() })
                        else NativeLyricsContent(ui.value)
                    }
                }
                activity.setContentView(pane)
                pane.viewTreeObserver.addOnDrawListener { draws.incrementAndGet() }
            }
            eventually("Native lyrics did not draw") { draws.get() > 12 }
            main { visible.value = false }
            SystemClock.sleep(2500)
            val resting = draws.get()
            SystemClock.sleep(1000)
            assertTrue("Native lyrics kept drawing while hidden", draws.get() - resting <= 2)
            main { ui.value = state(10_400, true); visible.value = true }
            eventually("Native did not resume") { draws.get() > resting + 8 }

            main { useWeb.value = true; ui.value = state(500, true) }
            eventually("Web lyrics did not load") {
                js(pane, "window.SpicyLyrics && SpicyLyrics._debug().lines") == "24"
            }
            js(pane, """window.testFrames = 0;
                const nativeRequest = window.requestAnimationFrame.bind(window);
                window.requestAnimationFrame = cb => nativeRequest(t => { ++window.testFrames; cb(t); });""")
            eventually("Web playback did not advance") { (js(pane, "window.testFrames")?.toIntOrNull() ?: 0) > 10 }
            main { visible.value = false }
            SystemClock.sleep(450)
            val atHide = js(pane, "window.testFrames")
            main { ui.value = state(28_500, false) }
            SystemClock.sleep(1000)
            assertEquals("Hidden WebView scheduled frames", atHide, js(pane, "window.testFrames"))
            main { visible.value = true }
            val index = "Array.from(document.querySelectorAll('.line')).indexOf(document.querySelector('.line.Active'))"
            eventually("WebView missed latest seek on reveal") { js(pane, index) == "14" }
            js(pane, "document.querySelectorAll('.line')[7].click()")
            eventually("Web seek callback missing") { seeks.get() == 14_000L }
            js(pane, "document.querySelector('.line').dispatchEvent(new Event('touchstart', {bubbles: true}))")
            eventually("Scroll callback missing") { scrolls.get() > 0 }
            main { useWeb.value = false }
            eventually("WebView remained attached") { js(pane, "true") == null }
        } finally {
            main { activity.finish() }
        }
    }
}
