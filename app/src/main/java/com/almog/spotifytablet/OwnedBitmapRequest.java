package com.almog.spotifytablet;

import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;
import java.util.function.Consumer;

/** Main-thread Glide target whose software bitmap is copied before background use.
 * The worker never reads a resource that Glide may have returned to its pool.
 * The receiver owns the copy and must release it after the last background read. */
final class OwnedBitmapRequest {
    private final Handler main = new Handler(Looper.getMainLooper());
    private RequestManager manager;
    private CustomTarget<Bitmap> target;

    void clear() {
        CustomTarget<Bitmap> old = target;
        RequestManager owner = manager;
        target = null;
        manager = null;
        if (old != null && owner != null) owner.clear(old);
    }

    void load(RequestManager owner, String model, int size, Consumer<Bitmap> ready) {
        clear();
        manager = owner;
        CustomTarget<Bitmap> next = new CustomTarget<Bitmap>() {
            private void releaseAfterCallback() {
                // Glide forbids clearing a request inside its own callback.
                main.post(() -> { if (target == this) clear(); });
            }
            @Override public void onResourceReady(@NonNull Bitmap resource, Transition<? super Bitmap> transition) {
                try {
                    if (target != this) return;
                    Bitmap.Config config = resource.getConfig();
                    Bitmap copy = resource.copy(config != null ? config : Bitmap.Config.ARGB_8888, false);
                    if (copy != null) ready.accept(copy);
                } finally { releaseAfterCallback(); }
            }
            @Override public void onLoadFailed(Drawable errorDrawable) { releaseAfterCallback(); }
            @Override public void onLoadCleared(Drawable placeholder) {}
        };
        target = next;
        owner.asBitmap().disallowHardwareConfig().override(size, size).load(model).into(next);
    }
}
