package com.almog.spotifytablet;

/** Single-writer pressure history. Only the immutable decision crosses to the UI thread. */
final class MemoryPressure {
    static final long CHECK_MS = 20_000L;
    static final long COLLECTION_MS = 60_000L;
    static final long NATIVE_LIMIT_BYTES = 70L << 20;
    static final long RESTART_SOFT_MB = 235;
    private static final long HARD_MB = 255;
    private static final long CLIMBING_MB = 200;
    private static final long CEILING_MB = 300;
    private static final long MIN_UPTIME_MS = 20 * 60_000L;
    private static final long HISTORY_MS = 15 * 60_000L;
    private static final int CHECKS = (int) (HISTORY_MS / CHECK_MS);
    private final long[] samples = new long[CHECKS];
    private final long[] times = new long[CHECKS];
    private int next, count;
    private long lastCollection = -COLLECTION_MS;
    private long stableNativeBytes;

    void observeNative(long bytes) {
        if (bytes <= NATIVE_LIMIT_BYTES) stableNativeBytes = 0;
    }

    /** Run on the diagnostics worker, at the actual collection start, for every caller. */
    boolean beginCollection(long now, long nativeBytes, boolean urgent) {
        if (!urgent) {
            long since = now - lastCollection;
            if (nativeBytes <= NATIVE_LIMIT_BYTES || since < COLLECTION_MS) return false;
            // Avoid repeatedly collecting the same live heap. Resume the normal cadence
            // on growth, and probe again within five minutes even if it stays flat.
            if (stableNativeBytes > 0 && nativeBytes < stableNativeBytes + (4L << 20)
                    && since < 5 * COLLECTION_MS) return false;
        }
        stableNativeBytes = 0;
        lastCollection = now;
        return true;
    }

    void collectionResult(long before, long after) {
        // Do not count growth during the observation window as reclaimed memory.
        if (after > NATIVE_LIMIT_BYTES && before - after < (2L << 20)) {
            stableNativeBytes = Math.min(before, after);
        }
    }

    static final class Decision {
        static final Decision NONE = new Decision(0, false, false, false);
        private final long measuredAt;
        private final boolean atChange, urgent, ceiling;

        private Decision(long measuredAt, boolean atChange, boolean urgent, boolean ceiling) {
            this.measuredAt = measuredAt;
            this.atChange = atChange;
            this.urgent = urgent;
            this.ceiling = ceiling;
        }

        private boolean fresh(long now) {
            return now >= measuredAt && now - measuredAt <= 2 * CHECK_MS;
        }

        boolean onTrackChange(long now) { return atChange && fresh(now); }

        boolean immediately(long now, boolean quiet) {
            return urgent && (quiet || ceiling) && fresh(now);
        }
    }

    Decision evaluate(long now, long uptime, long totalMb, boolean systemTight) {
        // Even an unproductive collection must not slow the regular checks near a restart.
        if (totalMb >= CLIMBING_MB) stableNativeBytes = 0;
        // A count of qualifying samples alone can bridge hours of low memory use or sleep.
        // Keep the existing 45 checks, allowing one extra check of scheduling jitter.
        samples[next] = totalMb;
        times[next] = now;
        next = (next + 1) % CHECKS;
        if (count < CHECKS) count++;
        long age = now - times[next];
        boolean rising = count == CHECKS && age >= HISTORY_MS - CHECK_MS
                && age <= HISTORY_MS + CHECK_MS && totalMb - samples[next] >= 30;
        boolean mature = uptime >= MIN_UPTIME_MS;
        boolean hard = totalMb >= HARD_MB;
        boolean wanted = totalMb >= RESTART_SOFT_MB || (totalMb >= CLIMBING_MB && rising)
                || (systemTight && totalMb >= 170);
        if (!wanted || (!mature && !hard)) return Decision.NONE;
        return new Decision(now, mature, hard || systemTight, totalMb >= CEILING_MB);
    }
}
