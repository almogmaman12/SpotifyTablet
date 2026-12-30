package com.almog.spotifytablet

import android.content.Intent
import android.os.Handler
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in on an idle dashboard. No preference edits, home automation or media commands. */
@RunWith(AndroidJUnit4::class)
class DashboardNavigationTest {
    @Test fun settingsRoundTripStopsAndRestartsDashboard() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("navigation") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val dashboard = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun field(name: String): Any? = MainActivity::class.java.getDeclaredField(name).run {
            isAccessible = true
            get(dashboard)
        }
        fun movement(name: String): Any = AodBurnInController::class.java.getDeclaredField(name).run {
            isAccessible = true
            get(field("aodController"))!!
        }
        fun pending(name: String) = (movement("handler") as Handler).hasCallbacks(movement(name) as Runnable)
        var clockStarted = false
        var toggleDeadline = 0L
        fun await(condition: () -> Boolean) {
            val end = SystemClock.elapsedRealtime() + 15000
            while (SystemClock.elapsedRealtime() < end) {
                var matched = false
                inst.runOnMainSync { matched = condition() }
                if (matched) return
                SystemClock.sleep(80)
            }
            error("Dashboard did not reach expected state")
        }
        val monitor = inst.addMonitor(SettingsActivity::class.java.name, null, false)
        try {
            // The player controls are installed by the asynchronous auth/bootstrap path.
            await {
                field("playbackStarted") == true && dashboard.hasWindowFocus() &&
                    dashboard.findViewById<View>(R.id.btnSettingsAOD).isShown
            }
            inst.runOnMainSync {
                clockStarted = movement("isClockActive") as Boolean
                toggleDeadline = movement("nextToggle") as Long
                check(pending("toggleMover"))
                for (id in intArrayOf(R.id.newBtnLight, R.id.btnLight, R.id.btnLightAOD, R.id.newBtnPrev,
                    R.id.newBtnNext, R.id.newBtnPlayPause, R.id.btnToggleUpdatesAOD, R.id.btnTargetAOD)) {
                    check(dashboard.findViewById<View>(id).hasOnClickListeners()) {
                        "Missing click listener on " + dashboard.resources.getResourceEntryName(id)
                    }
                }
                check(dashboard.findViewById<View>(R.id.btnSettingsAOD).performClick())
            }
            val settings = checkNotNull(monitor.waitForActivityWithTimeout(15000)) as SettingsActivity
            try {
                await { field("pollingSuspended") == true && settings.hasWindowFocus() }
                inst.runOnMainSync {
                    check(field("playerPoll") == null && field("queueFetch") == null)
                    check(!pending("clockMover") && !pending("toggleMover"))
                    val handler = field("handler") as Handler
                    for (name in listOf("bootstrap", "progressUpdater", "songUpdater", "clockTimeUpdater",
                        "shabbatUpdater", "weatherUpdater", "volumeUpdater")) {
                        check(!handler.hasCallbacks(field(name) as Runnable)) { name }
                    }
                    check(settings.findViewById<View>(R.id.btnBack).performClick())
                }
                await { field("pollingSuspended") == false && dashboard.hasWindowFocus() }
                inst.runOnMainSync {
                    check(dashboard.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
                    check(dashboard.findViewById<View>(R.id.clockOverlay).isShown)
                    check(pending("clockMover") == clockStarted)
                    check(pending("toggleMover"))
                    if (SystemClock.uptimeMillis() < toggleDeadline) {
                        check(movement("nextToggle") == toggleDeadline)
                    }
                }
            } finally { inst.runOnMainSync { if (!settings.isFinishing) settings.finish() } }
        } finally {
            inst.removeMonitor(monitor)
            inst.runOnMainSync { dashboard.finish() }
        }
    }
}
