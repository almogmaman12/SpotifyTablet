package com.almog.spotifytablet;

import org.junit.Test;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class ArtworkOptimizationTest {
    @Test public void reusedScratchMatchesOriginalPixels() {
        Random rng = new Random(451);
        for (int w : new int[]{1, 13, 32}) {
            int h = 17;
            int[] scratch = new int[w * h];
            for (float sigma : new float[]{0f, 0.7f, 2f, 12.5f, 25f}) {
                int[] original = new int[w * h];
                for (int i = 0; i < original.length; i++) original[i] = rng.nextInt();
                int[] reused = original.clone();
                BlurMath.gaussian(original, w, h, sigma);
                BlurMath.gaussian(reused, w, h, sigma, scratch);
                assertArrayEquals(original, reused);
            }
        }
    }

    @Test public void onlyNewestQueuedArtworkRunsInEachLane() throws Exception {
        ArtworkWorker worker = new ArtworkWorker();
        CountDownLatch entered = new CountDownLatch(1), unblock = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(2);
        AtomicInteger stale = new AtomicInteger();
        try {
            worker.submit(ArtworkWorker.BLUR, () -> {
                entered.countDown();
                try { unblock.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 100; i++) {
                worker.submit(ArtworkWorker.BLUR, stale::incrementAndGet);
                worker.submit(ArtworkWorker.PALETTE, stale::incrementAndGet);
            }
            worker.submit(ArtworkWorker.BLUR, finished::countDown);
            worker.submit(ArtworkWorker.PALETTE, finished::countDown);
            unblock.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            assertEquals(0, stale.get());
        } finally { unblock.countDown(); worker.close(); }
    }

    @Test public void releaseFollowsTheLastReadEvenDuringCloseAndReplacement() throws Exception {
        ArtworkWorker worker = new ArtworkWorker();
        CountDownLatch entered = new CountDownLatch(1), unblock = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger(), queued = new AtomicInteger(), skipped = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        try {
            worker.submit(ArtworkWorker.BLUR, () -> {
                entered.countDown();
                try {
                    if (unblock.await(10, TimeUnit.SECONDS) && active.get() == 0) reads.incrementAndGet();
                } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            }, () -> { active.incrementAndGet(); done.countDown(); });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 100; i++) {
                worker.submit(ArtworkWorker.BLUR, skipped::incrementAndGet, queued::incrementAndGet);
                worker.submit(ArtworkWorker.PALETTE, skipped::incrementAndGet, queued::incrementAndGet);
            }
            assertEquals(198, queued.get());
            worker.cancel(ArtworkWorker.PALETTE);
            assertEquals(199, queued.get());
            worker.close();
            worker.close();
            assertEquals(200, queued.get());
            worker.submit(ArtworkWorker.BLUR, skipped::incrementAndGet, queued::incrementAndGet);
            assertEquals(201, queued.get());
            assertEquals(0, active.get());
            unblock.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(1, active.get());
            assertEquals(1, reads.get());
            assertEquals(0, skipped.get());
        } finally { unblock.countDown(); worker.close(); }
    }

    @Test public void releaseRunsOnceOnFailureAndEarlyReturn() throws Exception {
        AtomicInteger releases = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(2);
        Runnable cleanup = () -> { releases.incrementAndGet(); done.countDown(); };
        try (ArtworkWorker worker = new ArtworkWorker()) {
            worker.submit(ArtworkWorker.BLUR, () -> { throw new IllegalStateException("test"); }, cleanup);
            worker.submit(ArtworkWorker.PALETTE, () -> { }, cleanup);
            assertTrue(done.await(5, TimeUnit.SECONDS));
        }
        assertEquals(2, releases.get());
    }
}
