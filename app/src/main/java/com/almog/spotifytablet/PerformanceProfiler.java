package com.almog.spotifytablet;

import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.AtomicFile;
import android.view.FrameMetrics;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Low-overhead local diagnostics. MemoryLog owns sampling and disk I/O; frame callbacks aggregate only. */
public final class PerformanceProfiler {
    private static final long SESSION = System.currentTimeMillis() -
            (SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime());
    private static final PerformanceHistory history = new PerformanceHistory();
    private static final Object framesLock = new Object();
    private static long count, late, sumUs, maxUs, gpuCount, gpuSumUs, dropped;
    private static long firstDraw = -1;
    private static boolean loaded;
    private static int samplesSinceCompaction = 60;
    private static long lastSample;
    private static volatile String report = "Collecting performance samples";
    private static volatile String growth = "Collecting performance samples";
    private PerformanceProfiler() {}

    static void frame(FrameMetrics m, int lost, long refreshBudgetNs) {
        long duration = m.getMetric(FrameMetrics.TOTAL_DURATION);
        long deadline = Build.VERSION.SDK_INT >= 31 ? m.getMetric(FrameMetrics.DEADLINE) : -1;
        long gpu = Build.VERSION.SDK_INT >= 31 ? m.getMetric(FrameMetrics.GPU_DURATION) : -1;
        synchronized (framesLock) {
            dropped += Math.max(0, lost);
            if (duration >= 0) {
                count++; sumUs += duration/1000; maxUs = Math.max(maxUs, duration/1000);
                if (duration > (deadline > 0 ? deadline : refreshBudgetNs)) late++;
            }
            if (gpu >= 0) { gpuCount++; gpuSumUs += gpu/1000; }
            if (firstDraw < 0 && m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1)
                firstDraw = SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime();
        }
    }
    private static AtomicFile file(Context app) {
        return new AtomicFile(new File(app.getFilesDir(), "performance-history-v1.tsv"));
    }
    static void sample(Context app, long pss, long java, long nativeHeap, long graphics,
                       long cpuPermille, int threads, int fds) {
        long elapsed = SystemClock.elapsedRealtime();
        if (lastSample != 0 && elapsed - lastSample < 55_000L) return;
        long now = System.currentTimeMillis();
        AtomicFile file = file(app);
        if (!loaded) {
            loaded = true;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(file.openRead(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    PerformanceHistory.Sample s = PerformanceHistory.Sample.decode(line);
                    if (s != null) history.add(s, now);
                }
            } catch (IOException ignored) {}
        }
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        long thermal = pm == null ? -1 : pm.getCurrentThermalStatus();
        PerformanceHistory.Sample s;
        synchronized (framesLock) {
            s = new PerformanceHistory.Sample(now, SESSION, pss, java, nativeHeap, graphics,
                cpuPermille, threads, fds, thermal, count, late, sumUs, maxUs, gpuCount, gpuSumUs, dropped, firstDraw);
            count = late = sumUs = maxUs = gpuCount = gpuSumUs = dropped = 0;
        }
        lastSample = elapsed;
        history.add(s, now);
        report = history.report();
        growth = history.growthHint();
        // Append one line per minute; compact atomically at startup and roughly hourly.
        // A truncated last line from a process death is discarded by decode on reload.
        if (samplesSinceCompaction >= 60) {
            FileOutputStream out = null;
            try {
                out = file.startWrite();
                StringBuilder b = new StringBuilder();
                for (PerformanceHistory.Sample item : history.entries()) b.append(item.encode()).append('\n');
                out.write(b.toString().getBytes(StandardCharsets.UTF_8));
                file.finishWrite(out);
                samplesSinceCompaction = 0;
            } catch (IOException e) {
                if (out != null) file.failWrite(out);
            }
        } else {
            try (FileOutputStream out = new FileOutputStream(file.getBaseFile(), true)) {
                out.write((s.encode() + "\n").getBytes(StandardCharsets.UTF_8));
                samplesSinceCompaction++;
            } catch (IOException e) { samplesSinceCompaction = 60; }
        }
    }
    public static String report() { return report; }
    public static String growthHint() { return growth; }
}
