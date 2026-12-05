package com.almog.spotifytablet;

import android.os.Handler;
import android.os.HandlerThread;
import android.view.Window;

/** Collect actual main-window frame durations without allocating on the rendering thread. */
final class WindowFrameProfiler {
    private HandlerThread worker;
    private Window.OnFrameMetricsAvailableListener listener;
    private Window window;
    private volatile int generation;
    void start(Window w, float refreshHz) {
        if (listener != null) return;
        final int current = ++generation;
        final long budget = (long)(1_000_000_000.0 / (refreshHz > 0 ? refreshHz : 60));
        HandlerThread t = new HandlerThread("frame-diagnostics", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        t.start();
        Window.OnFrameMetricsAvailableListener l = (win, metrics, lost) -> {
            if (generation == current) PerformanceProfiler.frame(metrics, lost, budget);
        };
        try {
            w.addOnFrameMetricsAvailableListener(l, new Handler(t.getLooper()));
            window = w; worker = t; listener = l;
        } catch (RuntimeException e) { t.quitSafely(); }
    }
    void stop() {
        ++generation;
        if (listener != null) {
            try { window.removeOnFrameMetricsAvailableListener(listener); } catch (RuntimeException ignored) {}
            listener = null;
            window = null;
        }
        if (worker != null) { worker.quitSafely(); worker = null; }
    }
}
