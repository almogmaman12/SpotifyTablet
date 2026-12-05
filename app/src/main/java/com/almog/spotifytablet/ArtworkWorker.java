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

    synchronized void cancel(int lane) {
        FutureTask<?> old = latest[lane];
        if (old != null) {
            // Do not interrupt a bitmap operation already in progress.
            if (executor.remove(old)) old.cancel(false);
            latest[lane] = null;
        }
    }

    synchronized void submit(int lane, Runnable action) {
        if (closed) return;
        cancel(lane);
        FutureTask<Void> next = new FutureTask<>(action, null);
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
