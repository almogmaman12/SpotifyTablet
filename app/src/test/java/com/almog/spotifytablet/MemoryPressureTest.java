package com.almog.spotifytablet;

import org.junit.Test;
import static org.junit.Assert.*;

public class MemoryPressureTest {
    private static final long START = 20 * 60_000L;
    private final MemoryPressure pressure = new MemoryPressure();
    private static final long MIB = 1L << 20;

    @Test public void allRoutineSourcesShareOneMinuteAndUseCurrentNativeSize() {
        assertFalse(pressure.beginCollection(START, 70 * MIB, false));
        assertTrue(pressure.beginCollection(START, 70 * MIB + 1, false));
        pressure.collectionResult(73 * MIB, 69 * MIB);
        assertFalse(pressure.beginCollection(START + 2_000, 71 * MIB, false));
        assertFalse(pressure.beginCollection(START + 59_999, 75 * MIB, false));
        assertTrue(pressure.beginCollection(START + 60_000, 75 * MIB, false));
    }

    @Test public void lowYieldBackoffEndsOnGrowthOrElapsedTime() {
        assertTrue(pressure.beginCollection(START, 76 * MIB, false));
        pressure.collectionResult(76 * MIB, 75 * MIB);
        assertFalse(pressure.beginCollection(START + 60_000, 75 * MIB, false));
        assertFalse(pressure.beginCollection(START + 70_000, 79 * MIB - 1, false));
        assertTrue(pressure.beginCollection(START + 80_000, 79 * MIB, false));
        pressure.collectionResult(79 * MIB, 81 * MIB);
        assertFalse(pressure.beginCollection(START + 379_999, 81 * MIB, false));
        assertTrue(pressure.beginCollection(START + 380_000, 81 * MIB, false));
    }

    @Test public void aNewPressureEpisodeOrHighPssRestoresNormalCadence() {
        assertTrue(pressure.beginCollection(START, 81 * MIB, false));
        pressure.collectionResult(81 * MIB, 81 * MIB);
        pressure.observeNative(68 * MIB);
        assertTrue(pressure.beginCollection(START + 60_000, 75 * MIB, false));
        pressure.collectionResult(75 * MIB, 75 * MIB);
        pressure.evaluate(START + 120_000, START, 200, false);
        assertTrue(pressure.beginCollection(START + 120_000, 75 * MIB, false));
    }

    @Test public void urgentCleanupBypassesRoutineBackoffAndCooldown() {
        assertTrue(pressure.beginCollection(START, 77 * MIB, false));
        pressure.collectionResult(77 * MIB, 77 * MIB);
        assertTrue(pressure.beginCollection(START + 5_000, 77 * MIB, true));
        assertTrue(pressure.beginCollection(START + 10_000, 40 * MIB, true));
        assertFalse(pressure.beginCollection(START + 60_000, 80 * MIB, false));
    }

    @Test public void softPressureWaitsForMaturityAndARealBoundary() {
        assertFalse(pressure.evaluate(START, START - 1, 235, false).onTrackChange(START));
        assertFalse(pressure.evaluate(START, START, 234, false).onTrackChange(START));
        MemoryPressure.Decision soft = pressure.evaluate(START, START, 235, false);
        assertTrue(soft.onTrackChange(START));
        assertFalse(soft.immediately(START, true));
        assertFalse(soft.onTrackChange(START + 2 * MemoryPressure.CHECK_MS + 1));
    }

    @Test public void hardPressureAllowsEarlyQuietRestartAndCeilingCannotWait() {
        assertFalse(pressure.evaluate(START, 1, 254, false).immediately(START, true));
        MemoryPressure.Decision hard = pressure.evaluate(START, 1, 255, false);
        assertTrue(hard.immediately(START, true));
        assertFalse(hard.immediately(START, false));
        assertFalse(hard.onTrackChange(START));
        assertFalse(pressure.evaluate(START, START, 299, false).immediately(START, false));
        assertTrue(pressure.evaluate(START, START, 300, false).immediately(START, false));
    }

    @Test public void quietHookRechecksAgeAndCurrentTabletPressure() {
        assertFalse(pressure.evaluate(START, START, 169, true).immediately(START, true));
        MemoryPressure.Decision d = pressure.evaluate(START, START, 170, true);
        assertTrue(d.immediately(START, true));
        assertFalse(d.immediately(START, false));
        assertFalse(d.immediately(START + 2 * MemoryPressure.CHECK_MS + 1, true));
        assertFalse(pressure.evaluate(START + 1, START, 170, false).immediately(START + 1, true));
        assertFalse(MemoryPressure.Decision.NONE.immediately(START, true));
    }

    private static boolean growth(long base, long end, long pause) {
        MemoryPressure series = new MemoryPressure();
        for (int i = 0; i < 44; i++) {
            long now = START + i * MemoryPressure.CHECK_MS;
            assertFalse(series.evaluate(now, now, base, false).onTrackChange(now));
        }
        long last = START + 44 * MemoryPressure.CHECK_MS + pause;
        return series.evaluate(last, last, end, false).onTrackChange(last);
    }

    @Test public void climbingRequiresBothThresholdsAndRecentHistory() {
        assertFalse(growth(169, 199, 0));
        assertFalse(growth(171, 200, 0));
        assertTrue(growth(170, 200, 0));
        assertTrue(growth(170, 200, 5_000));
        assertFalse(growth(170, 200, 2 * 60 * 60_000L));
    }
}
