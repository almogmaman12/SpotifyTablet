package com.almog.spotifytablet;

import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Only the newest queued operation per artwork lane survives rapid track skipping. */
final class ArtworkWorker implements AutoCloseable {
    static final int BLUR = 0, PALETTE = 1;
    private final FutureTask<?>[] latest = new FutureTask<?>[2];
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "artwork-worker");
                t.setDaemon(true);
                return t;
            });
    private boolean closed;

    private static final class ArtworkTask extends FutureTask<Void> {
        private Runnable release;

        ArtworkTask(Runnable action, Runnable release) {
            super(action, null);
            this.release = release;
        }

        @Override protected void done() {
            // Only queued tasks can be cancelled. A running task owns its input
            // until its read finishes, including on a stale or exceptional exit.
            Runnable cleanup = release;
            release = null;
            if (cleanup != null) cleanup.run();
        }
    }

    synchronized void cancel(int lane) {
        FutureTask<?> old = latest[lane];
        if (old != null) {
            // Do not interrupt a bitmap operation already in progress.
            if (executor.remove(old)) old.cancel(false);
            latest[lane] = null;
        }
    }

    void submit(int lane, Runnable action) {
        submit(lane, action, null);
    }

    synchronized void submit(int lane, Runnable action, Runnable release) {
        if (closed) {
            if (release != null) release.run();
            return;
        }
        cancel(lane);
        ArtworkTask next = new ArtworkTask(action, release);
        latest[lane] = next;
        executor.execute(next);
    }

    @Override public synchronized void close() {
        closed = true;
        cancel(BLUR);
        cancel(PALETTE);
        executor.shutdown(); // Let an already-running bitmap operation finish safely.
    }
}
