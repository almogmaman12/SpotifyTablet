package com.almog.spotifytablet;

import org.junit.Test;
import static org.junit.Assert.*;

public class PerformanceHistoryTest {
    private static PerformanceHistory.Sample sample(long time, long session, long pss, long nativeKb) {
        return new PerformanceHistory.Sample(time, session, pss, 30000, nativeKb, 20000, 150,
                20, 40, 0, 10, 1, 100000, 20000, 0, 0, 0, 750);
    }

    @Test public void roundTripAndRejectMalformed() {
        PerformanceHistory.Sample s = sample(1_000_000, 900_000, 200000, 50000);
        assertArrayEquals(s.v, PerformanceHistory.Sample.decode(s.encode()).v);
        assertNull(PerformanceHistory.Sample.decode("1\t2"));
        assertNull(PerformanceHistory.Sample.decode(s.encode().replaceFirst("1000000", "bad")));
    }
    @Test public void reportsSustainedGrowthButNotRestartOrStableHeap() {
        PerformanceHistory h = new PerformanceHistory();
        long session = 1_000_000;
        for (int i=0;i<45;i++) {
            long t = session+(i+6)*60_000L;
            h.add(sample(t,session,180000+i*1200,50000+i*900),t);
        }
        assertTrue(h.growthHint().contains("PSS"));
        assertTrue(h.growthHint().contains("Native heap"));
        long second = session+60*60_000L;
        h.add(sample(second,second,190000,55000),second);
        assertTrue(h.growthHint().contains("Needs"));
        for(int i=0;i<45;i++) {
            long t = second+(i+6)*60_000L;
            h.add(sample(t,second,190000,55000),t);
        }
        assertEquals("No sustained growth detected",h.growthHint());
    }
    @Test public void expiresOldHistoryAndCapsSize() {
        PerformanceHistory h = new PerformanceHistory();
        long now=200_000_000;
        h.add(sample(now-PerformanceHistory.DAY_MS-1,1_000_000,1,1),now);
        assertTrue(h.entries().isEmpty());
        for(int i=0;i<1700;i++) h.add(sample(now,1_000_000,1,1),now);
        assertEquals(PerformanceHistory.MAX,h.entries().size());
        assertTrue(h.report().contains("1700")==false);
    }
}
