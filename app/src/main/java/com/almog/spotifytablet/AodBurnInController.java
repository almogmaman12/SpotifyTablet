package com.almog.spotifytablet;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import java.lang.ref.WeakReference;
import java.util.Random;

/**
 * Encapsulates AOD (Always-On Display) clock and toggle button movement to protect against OLED burn-in.
 * Uses WeakReferences to prevent leaking Activity instances.
 */
public class AodBurnInController {
    private static final long CLOCK_MOVE_INTERVAL = 60000L;
    private static final long TOGGLE_MOVE_INTERVAL = 180000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final WeakReference<View> clockContentRef;
    private final WeakReference<View> toggleAodRef;
    private final Random random = new Random();

    private boolean isClockActive = false;
    private boolean isToggleActive = false;
    private boolean suspended;
    private long nextClock, nextToggle;
    private final View.OnLayoutChangeListener ready = new View.OnLayoutChangeListener() {
        @Override public void onLayoutChange(View view, int l, int t, int r, int b,
                                             int oldL, int oldT, int oldR, int oldB) {
            if (r <= l || b <= t) return;
            view.removeOnLayoutChangeListener(this);
            if (isClockActive && !suspended) moveClock();
        }
    };

    private final Runnable clockMover = new Runnable() {
        @Override
        public void run() {
            if (!isClockActive || suspended) return;
            moveClock();
            nextClock = SystemClock.uptimeMillis() + CLOCK_MOVE_INTERVAL;
            handler.postAtTime(this, nextClock);
        }
    };

    private final Runnable toggleMover = new Runnable() {
        @Override
        public void run() {
            if (!isToggleActive || suspended) return;
            moveToggle();
            nextToggle = SystemClock.uptimeMillis() + TOGGLE_MOVE_INTERVAL;
            handler.postAtTime(this, nextToggle);
        }
    };

    public AodBurnInController(View clockContent, View toggleAod) {
        this.clockContentRef = new WeakReference<>(clockContent);
        this.toggleAodRef = new WeakReference<>(toggleAod);
    }

    public void startClockMovement() {
        if (isClockActive) return;
        isClockActive = true;
        handler.removeCallbacks(clockMover);
        nextClock = SystemClock.uptimeMillis();
        if (!suspended) handler.postAtTime(clockMover, nextClock);
    }

    public void stopClockMovement() {
        isClockActive = false;
        handler.removeCallbacks(clockMover);
        View clockContent = clockContentRef.get();
        if (clockContent != null) {
            clockContent.removeOnLayoutChangeListener(ready);
            clockContent.animate().cancel();
        }
    }

    public void startToggleMovement() {
        if (isToggleActive) return;
        isToggleActive = true;
        handler.removeCallbacks(toggleMover);
        nextToggle = SystemClock.uptimeMillis();
        if (!suspended) handler.postAtTime(toggleMover, nextToggle);
    }

    public void stopToggleMovement() {
        isToggleActive = false;
        handler.removeCallbacks(toggleMover);
    }

    // A fresh dashboard can already show the clock before it has ever started
    // moving. Visiting Settings must neither start it nor reset a running timer.
    void suspendMovement() {
        if (suspended) return;
        suspended = true;
        handler.removeCallbacks(clockMover);
        handler.removeCallbacks(toggleMover);
        View clock = clockContentRef.get();
        if (clock != null) {
            clock.removeOnLayoutChangeListener(ready);
            if (isClockActive && (clock.getWidth() == 0 || clock.getHeight() == 0)) {
                nextClock = SystemClock.uptimeMillis();
            }
            // Let an already-started three-second translation keep its original
            // trajectory. No new movement runs until the dashboard returns.
        }
    }

    void resumeMovement() {
        if (!suspended) return;
        suspended = false;
        long now = SystemClock.uptimeMillis();
        if (isClockActive) handler.postAtTime(clockMover, Math.max(now, nextClock));
        if (isToggleActive) handler.postAtTime(toggleMover, Math.max(now, nextToggle));
    }

    private void moveClock() {
        View clockContent = clockContentRef.get();
        if (clockContent == null || clockContent.getContext() == null) return;

        int sw = clockContent.getResources().getDisplayMetrics().widthPixels;
        int sh = clockContent.getResources().getDisplayMetrics().heightPixels;
        int cw = clockContent.getWidth();
        int ch = clockContent.getHeight();

        if (cw == 0 || ch == 0) {
            // A hidden or detached view may never lay out. Do not spin the UI queue.
            clockContent.removeOnLayoutChangeListener(ready);
            clockContent.addOnLayoutChangeListener(ready);
            return;
        }

        float tx = random.nextInt(Math.max(1, sw - cw));
        float ty = random.nextInt(Math.max(1, sh - ch));

        clockContent.animate()
                .x(tx)
                .y(ty)
                .setDuration(3000)
                .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator())
                .start();
    }

    private void moveToggle() {
        View toggleAod = toggleAodRef.get();
        if (toggleAod == null) return;

        int dx = random.nextInt(15) - 7;
        int dy = random.nextInt(15) - 7;
        toggleAod.setTranslationX(dx);
        toggleAod.setTranslationY(dy);
    }

    public void cleanup() {
        stopClockMovement();
        stopToggleMovement();
        handler.removeCallbacksAndMessages(null);
    }
}
