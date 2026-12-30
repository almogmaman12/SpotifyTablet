package com.almog.spotifytablet;

/** Non-visual workload decisions; never changes rendering quality or user preferences. */
public final class PerformancePolicy {
    private PerformancePolicy() {}

    public static int prefetchDepth(int requested, boolean memoryTight, int thermalLevel) {
        if (requested <= 0) return 0;
        return memoryTight || thermalLevel >= 1 ? Math.min(requested, 1) : requested;
    }

    static int playbackPosition(int baseMs, long sampledAt, long now, float speed,
                                int durationMs, boolean playing) {
        if (!playing || durationMs <= 0) return baseMs;
        long elapsed = (long) ((now - sampledAt) * speed);
        return (int) Math.max(0, Math.min(baseMs + elapsed, durationMs));
    }

    public static boolean canSleep(boolean explicitPlaybackEvents, boolean hasFrameHook,
                                   boolean manualScrollCooldown, boolean userScrolling) {
        return explicitPlaybackEvents && !hasFrameHook && !manualScrollCooldown && !userScrolling;
    }
}
