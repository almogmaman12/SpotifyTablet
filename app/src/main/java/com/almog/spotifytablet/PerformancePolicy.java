package com.almog.spotifytablet;

/** Non-visual workload decisions; never changes rendering quality or user preferences. */
public final class PerformancePolicy {
    private PerformancePolicy() {}

    public static int prefetchDepth(int requested, boolean memoryTight, int thermalLevel) {
        if (requested <= 0) return 0;
        return memoryTight || thermalLevel >= 1 ? Math.min(requested, 1) : requested;
    }

    public static boolean canSleep(boolean explicitPlaybackEvents, boolean hasFrameHook,
                                   boolean manualScrollCooldown, boolean userScrolling) {
        return explicitPlaybackEvents && !hasFrameHook && !manualScrollCooldown && !userScrolling;
    }
}
