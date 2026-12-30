package com.almog.spotifytablet

import android.app.Instrumentation
import android.content.Intent
import android.net.TrafficStats
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in observation of normal refreshes, reporting only aggregate counts. No media commands. */
@RunWith(AndroidJUnit4::class)
class DashboardObservationTest {
    @Test fun observe() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("observeDashboard") == "true")
        val seconds = (args.getString("seconds")?.toIntOrNull() ?: 180).coerceIn(30, 900)
        val inst = InstrumentationRegistry.getInstrumentation()
        val uid = Process.myUid()
        fun bytes() = TrafficStats.getUidRxBytes(uid) + TrafficStats.getUidTxBytes(uid)
        fun metric(name: String) = Debug.getRuntimeStat("art.gc.$name")?.toLongOrNull() ?: -1L
        val start = SystemClock.elapsedRealtime()
        val epoch = System.currentTimeMillis()
        val cpu = Process.getElapsedCpuTime()
        val net = bytes()
        val allocated = metric("bytes-allocated")
        val gc = metric("gc-count")
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            SystemClock.sleep((seconds * 1000L - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(0))
            val result = JSONObject().put("scene", "normal").put("startMs", epoch)
                .put("elapsedMs", SystemClock.elapsedRealtime() - start)
                .put("cpuMs", Process.getElapsedCpuTime() - cpu)
                .put("networkBytes", bytes() - net)
                .put("allocated", metric("bytes-allocated") - allocated).put("gc", metric("gc-count") - gc)
            val calls = DiagLog.nets().filter { it.time >= epoch }
            result.put("requests", calls.size).put("failed", calls.count { it.failed() })
            for ((name, path) in listOf("spotify" to "/v1/me/player", "jellyfin" to "/Sessions",
                    "queue" to "/v1/me/player/queue")) {
                val times = calls.filter { it.path.endsWith(path) }.map { it.time - epoch }.sorted()
                result.put(name, org.json.JSONArray(times))
            }
            inst.sendStatus(0, Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\nOBSERVE $result\n")
            })
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
