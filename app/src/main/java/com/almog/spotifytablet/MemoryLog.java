package com.almog.spotifytablet;

import android.content.Context;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * One line a minute about the app's memory, kept in a small file. Android can end the app without leaving any
 * trace of its own; these lines survive that and show what was growing in the minutes before.
 */
public final class MemoryLog {
    private MemoryLog() {}

    private static final String FILE = "memory_log.txt";
    private static final int KEEP = 240; // four hours
    private static final long EVERY_MS = MemoryPressure.CHECK_MS;
    private static final int LOG_EVERY = 3;              // every third check also writes a line (once a minute)
    private static final long TIGHT_NATIVE_PLUS_JAVA_MB = 130;
    private static long lastUrgent = -MemoryPressure.COLLECTION_MS;
    private static int ticks;
    private static boolean started;
    private static volatile Context appContext;
    private static final java.util.concurrent.ScheduledExecutorService WORKER =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(task -> {
                Thread t = new Thread(task, "memory-diagnostics");
                t.setDaemon(true);
                return t;
            });
    private static boolean cleaning; // confined to WORKER
    private static int diskLines = -1;
    private static long previousCpuMs, previousCpuWallMs;

    public static final long RESTART_SOFT_MB = MemoryPressure.RESTART_SOFT_MB;
    private static final MemoryPressure pressure = new MemoryPressure();
    private static volatile MemoryPressure.Decision decision = MemoryPressure.Decision.NONE;
    private static volatile boolean tight;
    private static volatile Runnable restartHook;

    /** True while memory is short: callers skip optional work (like pre-measuring lyrics variants). */
    public static boolean isTight() { return tight; }

    public static void setRestartHook(Runnable hook) { restartHook = hook; }

    /** Whether the app has run long enough, and is large enough, that it should restart now. */
    public static boolean shouldRestartNow() {
        return decision.onTrackChange(android.os.SystemClock.elapsedRealtime());
    }

    static boolean shouldRestartImmediately(boolean quiet) {
        return decision.immediately(android.os.SystemClock.elapsedRealtime(), quiet);
    }

    public static long uptimeMs() {
        return android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime();
    }

    /** Adds a line to the memory log (events like song changes, so jumps can be matched to what caused them). */
    public static void note(String text) {
        Context app = appContext;
        if (app == null) return;
        final String line = new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date()) + "  " + text;
        WORKER.execute(() -> {
            try { write(app, line); } catch (Throwable ignored) { }
        });
    }

    public static synchronized void start(Context context) {
        if (started) return;
        started = true;
        final Context app = context.getApplicationContext();
        appContext = app;
        final SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
        WORKER.scheduleWithFixedDelay(() -> {
                try {
                    ticks++;
                    MemorySnapshot snapshot = new MemorySnapshot(app);
                    String note = guard(app, snapshot);
                    if (ticks % LOG_EVERY == 1 || !note.isEmpty()) write(app, sample(app, fmt, snapshot) + note);
                } catch (Throwable ignored) {
                    // Logging must never be the problem.
                }
        }, 0, EVERY_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    /** One worker tick. Query process memory lazily and at most once even on a logging tick. */
    private static final class MemorySnapshot {
        final android.app.ActivityManager.MemoryInfo system;
        final long javaBytes, nativeBytes;
        private Debug.MemoryInfo process;

        MemorySnapshot(Context app) {
            Runtime rt = Runtime.getRuntime();
            javaBytes = rt.totalMemory() - rt.freeMemory();
            nativeBytes = Debug.getNativeHeapAllocatedSize();
            android.app.ActivityManager am = (android.app.ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            system = am == null ? null : new android.app.ActivityManager.MemoryInfo();
            if (am != null) am.getMemoryInfo(system);
        }

        Debug.MemoryInfo process() {
            if (process == null) {
                process = new Debug.MemoryInfo();
                Debug.getMemoryInfo(process);
            }
            return process;
        }
    }

    /**
     * Acts before Android does: when the app or the whole tablet is short of memory, frees what can be fetched again
     * (old pictures, cached lyrics, text-layout garbage). Cheap to check, and it runs at most once a minute.
     */
    private static String guard(Context app, MemorySnapshot snapshot) {
        long mine = (snapshot.javaBytes + snapshot.nativeBytes) >> 20;
        android.app.ActivityManager.MemoryInfo si = snapshot.system;
        boolean systemTight = si != null && (si.lowMemory || si.availMem < si.threshold * 2L);
        long now = android.os.SystemClock.elapsedRealtime();
        boolean nativeHigh = snapshot.nativeBytes > MemoryPressure.NATIVE_LIMIT_BYTES;
        pressure.observeNative(snapshot.nativeBytes);
        boolean appTight = mine >= TIGHT_NATIVE_PLUS_JAVA_MB;
        tight = nativeHigh || appTight || systemTight;

        // The app's total (what Android counts against it), only measured once it is big enough to matter.
        if (mine >= 70 && uptimeMs() >= 3 * 60_000L) {
            long total = snapshot.process().getTotalPss() >> 10;
            decision = pressure.evaluate(now, uptimeMs(), total, systemTight);
            Runnable hook = restartHook;
            // The UI rechecks both pressure and visibility when it actually handles the post.
            if (hook != null && decision.immediately(now, true)) hook.run();
        } else {
            decision = MemoryPressure.Decision.NONE;
        }

        if (!tight) return "";
        boolean urgent = appTight || systemTight;
        if (urgent) {
            if (now - lastUrgent < MemoryPressure.COLLECTION_MS) return "";
            lastUrgent = now;
            new Handler(Looper.getMainLooper()).post(() -> {
                try { com.bumptech.glide.Glide.get(app).clearMemory(); }
                catch (Throwable ignored) { }
            });
            com.almog.spotifytablet.lyrics.repository.LyricsRepository.trimMemory();
        }
        collect(app, urgent);
        return systemTight ? "  [tablet short of memory]" : appTight ? "  [app memory high]" : "";
    }

    /** The periodic guard, pause and lyrics callbacks share one collection budget. */
    private static void collect(Context app, boolean urgent) {
        if (cleaning) return;
        final long before = Debug.getNativeHeapAllocatedSize();
        if (!pressure.beginCollection(android.os.SystemClock.elapsedRealtime(), before, urgent)) return;
        cleaning = true;
        try {
            Runtime.getRuntime().gc();
            WORKER.schedule(() -> {
                try {
                    long after = Debug.getNativeHeapAllocatedSize();
                    pressure.collectionResult(before, after);
                    String stamp = new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date());
                    write(app, stamp + "  cleanup: native " + (before >> 20) + " MB -> " + (after >> 20) + " MB");
                } catch (Throwable ignored) {
                } finally { cleaning = false; }
            }, 1500, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) { cleaning = false; }
    }

    /** Routine cleanup is pressure-triggered, not an unconditional GC per song/pause. */
    public static void requestCollectionIfNeeded(Context context) {
        Context app = context.getApplicationContext();
        WORKER.execute(() -> collect(app, false));
    }

    /** For when Android says memory is short. */
    public static void cleanUpNow(Context context) {
        Context app = context.getApplicationContext();
        WORKER.execute(() -> collect(app, true));
    }

    private static String sample(Context app, SimpleDateFormat fmt, MemorySnapshot snapshot) {
        long javaUsed = snapshot.javaBytes >> 20;
        long nativeHeap = snapshot.nativeBytes >> 20;
        Debug.MemoryInfo mi = snapshot.process();
        String gfx = mi.getMemoryStat("summary.graphics");
        String code = mi.getMemoryStat("summary.code");
        long avail = snapshot.system == null ? -1 : snapshot.system.availMem >> 20;
        long now = android.os.SystemClock.elapsedRealtime();
        long cpu = android.os.Process.getElapsedCpuTime();
        long cpuPermille = previousCpuWallMs > 0 && now > previousCpuWallMs
                ? Math.round(1000.0 * (cpu - previousCpuMs) / (now - previousCpuWallMs)) : -1;
        String cpuPercent = cpuPermille >= 0 ? String.format(Locale.US, "%.1f%%", cpuPermille / 10.0) : "warming up";
        previousCpuMs = cpu;
        previousCpuWallMs = now;
        int threads = threadCount(), fds = fdCount();
        try {
            long graphics = gfx == null ? -1 : Long.parseLong(gfx);
            PerformanceProfiler.sample(app, mi.getTotalPss(), snapshot.javaBytes >> 10,
                    snapshot.nativeBytes >> 10, graphics, cpuPermille, threads, fds);
        } catch (RuntimeException ignored) { /* Diagnostics must not affect playback. */ }
        return fmt.format(new Date()) + "  cpu " + cpuPercent + "  java " + javaUsed + " MB  native " + nativeHeap + " MB  graphics "
                + kb(gfx) + " MB  code " + kb(code) + " MB  total " + (mi.getTotalPss() >> 10) + " MB  tablet free " + avail + " MB  threads " + threads + "  fds " + fds;
    }

    public static int threadCount() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/status"))) {
            String l;
            while ((l = r.readLine()) != null) if (l.startsWith("Threads:")) return Integer.parseInt(l.substring(8).trim());
        } catch (Throwable ignored) {
        }
        return -1;
    }

    public static int fdCount() {
        try {
            String[] f = new File("/proc/self/fd").list();
            return f == null ? -1 : f.length;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String kb(String value) {
        try { return String.valueOf(Long.parseLong(value) >> 10); } catch (Exception e) { return "?"; }
    }

    private static synchronized void write(Context app, String line) throws Exception {
        if (diskLines < 0) diskLines = readLines(app).size();
        File file = new File(app.getFilesDir(), FILE);
        if (diskLines >= KEEP * 2) {
            List<String> lines = readLines(app);
            lines.add(line);
            StringBuilder sb = new StringBuilder();
            for (int i = Math.max(0, lines.size() - KEEP); i < lines.size(); i++)
                sb.append(lines.get(i)).append('\n');
            android.util.AtomicFile atomic = new android.util.AtomicFile(file);
            FileOutputStream out = atomic.startWrite();
            try {
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                atomic.finishWrite(out);
                diskLines = Math.min(KEEP, lines.size());
            } catch (Exception e) {
                atomic.failWrite(out);
                throw e;
            }
        } else {
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                diskLines++;
            }
        }
    }

    private static List<String> readLines(Context app) {
        List<String> out = new ArrayList<>();
        File f = new File(app.getFilesDir(), FILE);
        if (!f.exists()) return out;
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) out.add(l);
        } catch (Exception ignored) {
        }
        return out;
    }

    /** The newest [count] lines, oldest first, for the debug page. */
    public static synchronized String recent(Context context, int count) {
        List<String> lines = readLines(context.getApplicationContext());
        if (lines.isEmpty()) return "Nothing yet. A line is added every minute while the app runs.";
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, lines.size() - Math.min(count, KEEP)); i < lines.size(); i++) sb.append(lines.get(i)).append('\n');
        return sb.toString();
    }
}
