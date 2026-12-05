package com.almog.spotifytablet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Numeric-only bounded history and conservative memory-growth hints; no Android dependencies. */
final class PerformanceHistory {
    static final long DAY_MS = 86_400_000L;
    static final int MAX = 1600;
    static final class Sample {
        final long[] v;
        // time, session, pss KiB, java KiB, native KiB, graphics KiB, CPU permille of one core,
        // threads, fds, thermal, frame count, late frames, frame sum us, max us, GPU count,
        // GPU sum us, dropped callbacks, first-draw ms
        Sample(long... v) {
            if (v.length != 18) throw new IllegalArgumentException("Invalid sample");
            this.v = v.clone();
        }
        String encode() {
            StringBuilder s = new StringBuilder();
            for (long n : v) { if (s.length() > 0) s.append('\t'); s.append(n); }
            return s.toString();
        }
        static Sample decode(String s) {
            String[] p = s.split("\\t");
            if (p.length != 18) return null;
            try {
                long[] v = new long[18];
                for (int i = 0; i < v.length; i++) v[i] = Long.parseLong(p[i]);
                if (v[0] <= 0 || v[1] <= 0 || v[2] < 0) return null;
                return new Sample(v);
            } catch (NumberFormatException e) { return null; }
        }
    }
    private final ArrayList<Sample> samples = new ArrayList<>();
    void add(Sample s, long now) {
        samples.add(s);
        prune(now);
    }
    void prune(long now) {
        samples.removeIf(s -> s.v[0] < now - DAY_MS || s.v[0] > now + 60_000L);
        while (samples.size() > MAX) samples.remove(0);
    }
    List<Sample> entries() { return new ArrayList<>(samples); }

    private static long median(List<Sample> s, int start, int end, int column) {
        long[] values = new long[end - start];
        int n = 0;
        for (int i = start; i < end; i++) {
            long v = s.get(i).v[column];
            if (v >= 0) values[n++] = v;
        }
        if (n < 3) return -1;
        Arrays.sort(values, 0, n);
        return values[n / 2];
    }
    /** Compare three successive windows after warm-up, only within one process. Not proof of a leak. */
    String growthHint() {
        if (samples.isEmpty()) return "Collecting samples";
        long session = samples.get(samples.size() - 1).v[1];
        ArrayList<Sample> same = new ArrayList<>();
        for (Sample s : samples) if (s.v[1] == session && s.v[0] >= session + 5 * 60_000L) same.add(s);
        if (same.size() < 25 || same.get(same.size()-1).v[0] - same.get(0).v[0] < 30 * 60_000L)
            return "Needs at least 30 minutes after warm-up";
        int n = same.size();
        int w = Math.min(5, n / 3);
        int middle = n / 2 - w / 2;
        String[] names = {"PSS", "Java heap", "Native heap", "Graphics", "Threads", "Open files"};
        int[] cols = {2, 3, 4, 5, 7, 8};
        long[] limits = {24 * 1024L, 12 * 1024L, 16 * 1024L, 16 * 1024L, 8, 12};
        ArrayList<String> warnings = new ArrayList<>();
        for (int j = 0; j < cols.length; j++) {
            long a = median(same, 0, w, cols[j]), b = median(same, middle, middle + w, cols[j]),
                c = median(same, n - w, n, cols[j]);
            if (a >= 0 && b >= 0 && c >= 0 && b >= a + limits[j]/4 &&
                    c >= b + limits[j]/4 && c-a >= limits[j]) {
                warnings.add(names[j] + " +" + (j < 4 ? ((c-a)/1024) + " MB" : (c-a)));
            }
        }
        return warnings.isEmpty() ? "No sustained growth detected" : "Investigate: " + String.join(", ", warnings);
    }

    String report() {
        if (samples.isEmpty()) return "Collecting performance samples";
        long peak = 0, sum = 0, cpu = 0, cpuN = 0, frames = 0, late = 0, duration = 0, max = 0,
            gpuFrames = 0, gpuSum = 0, dropped = 0, sessions = 0, previous = -1, first = -1, hot = 0;
        for (Sample s : samples) {
            long[] v = s.v;
            peak = Math.max(peak, v[2]); sum += v[2];
            if (v[6] >= 0) { cpu += v[6]; cpuN++; }
            if (v[9] >= 2) hot++;
            frames += v[10]; late += v[11]; duration += v[12]; max = Math.max(max, v[13]);
            gpuFrames += v[14]; gpuSum += v[15]; dropped += v[16];
            if (previous != v[1]) { sessions++; previous = v[1]; first = -1; }
            if (v[17] >= 0) first = v[17];
        }
        long[] last = samples.get(samples.size()-1).v;
        long span = Math.max(0, (last[0] - samples.get(0).v[0]) / 60_000L);
        return String.format(Locale.US, "%d samples over %d min; %d observed process sessions\nPSS latest / avg / peak: %.1f / %.1f / %.1f MB\nCPU mean (one core = 100%%): %s\nWindow frames: %d; over deadline: %s; mean / max: %s\nGPU duration (supported frames only): %s\nDropped metric callbacks: %d; moderate+ thermal samples: %d\nLatest process first-draw proxy: %s",
            samples.size(), span, sessions, last[2]/1024.0, sum/(1024.0*samples.size()), peak/1024.0,
            cpuN == 0 ? "unavailable" : String.format(Locale.US,"%.1f%%",cpu/(10.0*cpuN)),
            frames, frames == 0 ? "unavailable" : String.format(Locale.US,"%.1f%%",late*100.0/frames),
            frames == 0 ? "unavailable" : String.format(Locale.US,"%.2f / %.2f ms", duration/(1000.0*frames),max/1000.0),
            gpuFrames == 0 ? "unavailable" : String.format(Locale.US,"%.2f ms (%d frames)",gpuSum/(1000.0*gpuFrames),gpuFrames),
            dropped, hot, first < 0 ? "unavailable" : first + " ms");
    }
}
