package com.almog.spotifytablet;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import java.util.Arrays;

/**
 * Makes the blurred cover for the player background once, on a small copy, so the GPU doesn't blur a
 * full-screen image on every frame. The picture is cropped to the screen's shape (like the ImageView's
 * centerCrop), blurred with the same strength as before (scaled down with the image), and the
 * ImageView stretches it back up: the blur is so soft that the small size is not visible.
 */
public final class BackgroundBlur {
    /** The blurred copy is this many times smaller than the screen. */
    private static final int DOWNSCALE = 8;

    /** Settings: how dark the edges of the background get, in percent (0 is off). Read on the blur thread. */
    public static volatile int vignettePct = 0;
    /** How bright the latest blurred background is, 0 (black) to 1 (white); read on the main thread after a render. */
    public static volatile float lastLuma = 0f;

    private BackgroundBlur() {}

    // Scratch arrays are reused, but a published bitmap is never written into again:
    // the crossfade may still be displaying both of the preceding pictures.
    private static int[] pixels, scratch;
    // A new track can have the same cover (or a completely different image at the same URL).
    // Compare every pixel entering the filter. No hashes, approximate matches or full covers.
    private static volatile CachedBlur previous;

    private static final class CachedBlur {
        final int[] input;
        final float sigma;
        final int vignette, generation;
        final Result result;

        CachedBlur(int[] input, float sigma, int vignette, Result result) {
            this.input = input;
            this.sigma = sigma;
            this.vignette = vignette;
            this.result = result;
            generation = result.bitmap.getGenerationId();
        }

        boolean matches(int[] px, int w, int h, float strength, int edge) {
            Bitmap b = result.bitmap;
            return !b.isRecycled() && b.getGenerationId() == generation
                    && b.getWidth() == w && b.getHeight() == h && sigma == strength
                    && vignette == edge && Arrays.equals(input, px);
        }
    }

    static void trimMemory() {
        // Do not wait on an in-progress convolution or recycle a visible crossfade.
        previous = null;
    }

    static final class Result {
        final Bitmap bitmap;
        final float luma;
        Result(Bitmap bitmap, float luma) { this.bitmap = bitmap; this.luma = luma; }
    }

    /** [sigmaPx] is the blur strength in screen pixels (the old RenderEffect radius). Blocking; call off the main thread. */
    public static synchronized Bitmap render(Bitmap cover, int viewW, int viewH, float sigmaPx) {
        return renderResult(cover, viewW, viewH, sigmaPx).bitmap;
    }

    static synchronized Result renderResult(Bitmap cover, int viewW, int viewH, float sigmaPx) {
        int tw = Math.max(16, viewW / DOWNSCALE), th = Math.max(16, viewH / DOWNSCALE);
        // Which part of the cover the screen shows with centerCrop.
        float scale = Math.max((float) tw / cover.getWidth(), (float) th / cover.getHeight());
        int srcW = Math.min(cover.getWidth(), Math.round(tw / scale));
        int srcH = Math.min(cover.getHeight(), Math.round(th / scale));
        int srcX = (cover.getWidth() - srcW) / 2, srcY = (cover.getHeight() - srcH) / 2;

        Bitmap small = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        new Canvas(small).drawBitmap(cover, new Rect(srcX, srcY, srcX + srcW, srcY + srcH), new Rect(0, 0, tw, th), paint);

        if (pixels == null || pixels.length != tw * th) {
            pixels = new int[tw * th];
            scratch = new int[tw * th];
        }
        int[] px = pixels;
        small.getPixels(px, 0, tw, 0, 0, tw, th);
        int v = vignettePct;
        CachedBlur old = previous;
        if (old != null && old.matches(px, tw, th, sigmaPx, v)) {
            small.recycle();
            lastLuma = old.result.luma;
            return old.result;
        }
        int[] input = px.clone();
        BlurMath.gaussian(px, tw, th, sigmaPx / DOWNSCALE, scratch);
        small.setPixels(px, 0, tw, 0, 0, tw, th);
        long sum = 0;
        int n = 0;
        for (int i = 0; i < px.length; i += 3, n++) {
            int c = px[i];
            sum += (299 * ((c >> 16) & 0xFF) + 587 * ((c >> 8) & 0xFF) + 114 * (c & 0xFF)) / 1000;
        }
        lastLuma = n > 0 ? sum / (n * 255f) : 0f;
        if (v > 0) {
            // Darkens the corners smoothly, inside the picture itself, so there is never an edge over the lyrics.
            float r = (float) Math.hypot(tw, th) / 2f;
            Paint vp = new Paint(Paint.ANTI_ALIAS_FLAG);
            vp.setShader(new android.graphics.RadialGradient(tw / 2f, th / 2f, r,
                    new int[]{0x00000000, 0x00000000, ((int) (Math.min(100, v) * 2.2f) << 24)},
                    new float[]{0f, 0.45f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            new Canvas(small).drawRect(0, 0, tw, th, vp);
        }
        Result result = new Result(small, lastLuma);
        previous = new CachedBlur(input, sigmaPx, v, result);
        return result;
    }
}
