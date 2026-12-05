package com.almog.spotifytablet;

import android.os.Handler;

/** One lifecycle-bound periodic UI task, with no duplicate callbacks. All calls are on main. */
final class PeriodicUiTask implements Runnable {
    private final Handler handler;
    private final long intervalMs;
    private final Runnable action;
    private boolean running;
    PeriodicUiTask(Handler handler, long intervalMs, Runnable action) {
        this.handler = handler; this.intervalMs = intervalMs; this.action = action;
    }
    void start() {
        stop();
        running = true;
        handler.post(this);
    }
    void stop() {
        running = false;
        handler.removeCallbacks(this);
    }
    @Override public void run() {
        if (!running) return;
        action.run();
        if (running) handler.postDelayed(this, intervalMs);
    }
}
