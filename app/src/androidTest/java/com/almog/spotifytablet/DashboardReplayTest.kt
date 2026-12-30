package com.almog.spotifytablet

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.net.TrafficStats
import android.os.*
import android.util.Base64
import android.view.FrameMetrics
import android.view.View
import android.view.Window
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.almog.spotifytablet.lyrics.model.*
import com.almog.spotifytablet.lyrics.viewmodel.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToInt

/**
 * Opt-in, silent dashboard replay. The same test APK can exercise both installed versions.
 * Uses private test input in memory, never sends playback/automation commands or writes preferences.
 * Run only on an idle test dashboard. The host must relaunch MainActivity after instrumentation.
 */
@RunWith(AndroidJUnit4::class)
class DashboardReplayTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private lateinit var activity: MainActivity
    private val metricThread = HandlerThread("replay-metrics")
    private val frames = mutableListOf<Long>()
    private val gpu = mutableListOf<Long>()
    private var dropped = 0
    private val listener = Window.OnFrameMetricsAvailableListener { _, m, lost ->
        synchronized(frames) {
            frames.add(m.getMetric(FrameMetrics.TOTAL_DURATION))
            if (Build.VERSION.SDK_INT >= 31) gpu.add(m.getMetric(FrameMetrics.GPU_DURATION))
            dropped += lost
        }
    }

    private fun main(action: () -> Unit) = inst.runOnMainSync(action)
    private fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun call(name: String, vararg params: Any?) {
        val method = MainActivity::class.java.declaredMethods.single {
            it.name == name && it.parameterTypes.size == params.size &&
                it.parameterTypes.indices.all { i -> it.parameterTypes[i].isPrimitive || it.parameterTypes[i].isInstance(params[i]) }
        }
        method.isAccessible = true
        method.invoke(activity, *params)
    }
    private fun report(message: String) {
        inst.sendStatus(0, Bundle().apply { putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\nREPLAY $message\n") })
    }
    private fun image(variant: Int): String {
        val bitmap = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
        val painter = android.graphics.Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, 640f, 640f,
                if (variant == 0) 0xff356799.toInt() else 0xffd46553.toInt(),
                if (variant == 0) 0xffe8ad3f.toInt() else 0xff281149.toInt(), android.graphics.Shader.TileMode.CLAMP)
        }
        android.graphics.Canvas(bitmap).drawRect(0f, 0f, 640f, 640f, painter)
        val bytes = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        bitmap.recycle()
        return "data:image/png;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }
    private val track = LyricTrack(true, List(68) { row ->
        val start = row * 3000L
        val tokens = listOf("Sample", "timing", "window", (row + 1).toString())
        val stamps = listOf(0L, 550L, 1100L, 2490L, 2890L)
        LyricLine(start, start + 2890, tokens.mapIndexed { i, token ->
            WordSync(token, start + stamps[i], start + stamps[i + 1], i != tokens.lastIndex)
        }, tokens.joinToString(" "))
    }, "Offline test")
    private val title = "Dashboard replay"
    private val artist = "Timing fixture"

    @Suppress("UNCHECKED_CAST")
    private fun showTrack(img: String, position: Int, playing: Boolean, id: String) {
        val vm = field("lyricsViewModel").get(activity) as LyricsViewModel
        val state = LyricsViewModel::class.java.getDeclaredField("_uiState").run {
            isAccessible = true
            get(vm) as MutableStateFlow<LyricsUiState>
        }
        field("lastBlurredTrackId").set(activity, id)
        field("pausedSongTitle").set(activity, title)
        field("pausedSongArtist").set(activity, artist)
        field("durationMs").setInt(activity, 204000)
        field("progressMs").setInt(activity, position)
        field("lastProgressTimestamp").setLong(activity, System.currentTimeMillis())
        field("lastPlayTimestamp").setLong(activity, System.currentTimeMillis())
        field("isPlaying").setBoolean(activity, playing)
        field("isSongPaused").setBoolean(activity, !playing)
        state.value = LyricsUiState(track, position.toLong(), position / 3000,
            PlaybackAnchor(position.toLong(), SystemClock.elapsedRealtime(), playing))
        call("showClock", false)
        call("updateUIForSong", title, artist, img, true)
        call("updateProgressDisplay", position)
    }
    private val parsedSpotify = MainActivity::class.java.declaredMethods.any {
        it.name == "parseCurrentSong" && it.parameterTypes.singleOrNull() == JSONObject::class.java
    }
    private fun play(source: String, position: Int, playing: Boolean) {
        field("currentAutoEffectiveSource").set(activity, source)
        call("updateSourceTheme", "auto")
        if (!playing) field("lastPlayTimestamp").setLong(activity, System.currentTimeMillis() + 120000)
        if (source == "spotify") {
            val body = JSONObject().put("is_playing", playing).put("progress_ms", position)
                .put("item", JSONObject().put("id", "fixture").put("duration_ms", 204000)
                    .put("name", title).put("artists", org.json.JSONArray().put(JSONObject().put("name", artist))))
            // Older builds accepted the unparsed response. Keep the workload portable.
            call("parseCurrentSong", if (parsedSpotify) body else body.toString())
        } else {
            val body = JSONObject().put("Id", "offline")
                .put("PlayState", JSONObject().put("IsPaused", !playing).put("PositionTicks", position * 10000L))
                .put("NowPlayingItem", JSONObject().put("Name", title).put("Id", "fixture")
                    .put("Artists", org.json.JSONArray().put(artist)).put("RunTimeTicks", 2040000000L))
            call("parseJellyfinSessionAndUpdate", body)
        }
        check(field("isPlaying").getBoolean(activity) == playing)
        check(activity.findViewById<View>(R.id.clockOverlay).visibility != View.VISIBLE)
        if (!playing) call("updateProgressDisplay", position)
    }
    private fun capture(name: String) {
        check(activity.hasWindowFocus())
        val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
        val dir = File(activity.cacheDir, "dashboard-replay").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun metric(key: String) = Debug.getRuntimeStat(key)?.toLongOrNull() ?: -1L
    private fun measure(label: String, seconds: Int, tick: ((Int) -> Unit)? = null) {
        val uid = Process.myUid()
        val bytes = metric("art.gc.bytes-allocated")
        val gc = metric("art.gc.gc-count")
        val net = TrafficStats.getUidRxBytes(uid) + TrafficStats.getUidTxBytes(uid)
        synchronized(frames) { frames.clear(); gpu.clear(); dropped = 0 }
        val cpu = Process.getElapsedCpuTime()
        val start = SystemClock.elapsedRealtime()
        val epoch = System.currentTimeMillis()
        var next = 5000
        while (true) {
            val now = (SystemClock.elapsedRealtime() - start).toInt()
            if (now >= seconds * 1000) break
            if (tick != null && now >= next) {
                main { tick(now) }
                next += 5000
            }
            SystemClock.sleep(minOf(1000L, seconds * 1000L - now))
        }
        val elapsed = SystemClock.elapsedRealtime() - start
        val spent = Process.getElapsedCpuTime() - cpu
        val result = JSONObject().put("scene", label).put("startMs",epoch).put("elapsedMs", elapsed)
            .put("cpuMs", spent).put("cpuPct", spent * 100.0 / elapsed)
            .put("allocated", metric("art.gc.bytes-allocated") - bytes).put("gc", metric("art.gc.gc-count") - gc)
            .put("networkBytes", TrafficStats.getUidRxBytes(uid) + TrafficStats.getUidTxBytes(uid) - net)
        synchronized(frames) {
            val durations = frames.sorted()
            val valid = gpu.filter { it > 0 }
            fun pct(k: Double) = if (durations.isEmpty()) -1L else durations[(k * durations.lastIndex).roundToInt()] / 1000
            result.put("frames", durations.size).put("p50us", pct(.5)).put("p95us", pct(.95))
                .put("gpuUs", if (valid.isEmpty()) -1 else (valid.average() / 1000).roundToInt())
                .put("late", durations.count { it > 16_666_667L }).put("lost", dropped)
        }
        result.put("pssKiB", Debug.getPss())
        report(result.toString())
    }

    @Test fun replay() {
        assumeTrue(args.getString("dashboardReplay") == "true")
        val seconds = (args.getString("seconds")?.toIntOrNull() ?: 60).coerceIn(10, 150)
        val art = image(0)
        val other = image(1)
        // Replace only the bootstrap request with deterministic, in-memory playback events.
        // The regular view hierarchy, per-frame animations, progress and diagnostic callbacks run.
        val lifecycle = ActivityLifecycleCallback { a, stage ->
            if (stage == Stage.CREATED && a is MainActivity) {
                (field("handler").get(a) as Handler).removeCallbacksAndMessages(null)
            }
        }
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        monitor.addLifecycleCallback(lifecycle)
        try {
            activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        } finally { monitor.removeLifecycleCallback(lifecycle) }
        metricThread.start()
        try {
            main {
                activity.window.addOnFrameMetricsAvailableListener(listener, Handler(metricThread.looper))
                (field("handler").get(activity) as Handler).removeCallbacks(field("songUpdater").get(activity) as Runnable)
                field("mediaSource").set(activity, "spotify")
                field("accessToken").set(activity, null)
                showTrack(art, 16400, false, "fixture")
            }
            SystemClock.sleep(8500)
            main {
                check(activity.findViewById<android.widget.ImageView>(R.id.newAlbumArt).drawable != null)
                check(activity.findViewById<View>(R.id.clockOverlay).visibility != View.VISIBLE)
            }
            capture("paused")
            measure("paused", seconds / 2)
            for (source in listOf("spotify", "jellyfin")) {
                val t = SystemClock.elapsedRealtime()
                main { play(source, 21000, true) }
                SystemClock.sleep(5000)
                measure(source, seconds) {
                    play(source, (21000 + SystemClock.elapsedRealtime() - t).toInt(), true)
                }
                main { play(source, 46600, false) }
                SystemClock.sleep(4500)
                capture(source)
            }
            main { showTrack(art, 54000, true, "fixture") }
            SystemClock.sleep(4500)
            measure("transition", 25) { ms ->
                showTrack(if (ms < 15000) art else other, 54000 + ms, true, "fixture$ms")
            }
            main { playAfterTransition() }
            SystemClock.sleep(6500)
            measure("clock", maxOf(15, seconds))
        } finally {
            main {
                activity.window.removeOnFrameMetricsAvailableListener(listener)
                activity.finish()
            }
            metricThread.quitSafely()
        }
    }
    private fun playAfterTransition() {
        field("isPlaying").setBoolean(activity, false)
        field("isSongPaused").setBoolean(activity, true)
        (field("lyricsViewModel").get(activity) as LyricsViewModel).setPlaybackAnchor(79000L, false)
        call("showClock", true)
    }
}
