package org.phoenixpersonal.gr.palette;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.View;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** One bounded live Surface sample shared by camera chrome. All published images are immutable. */
final class PreviewSurfaceGlass {
    static final int MAX_EDGE = 256;
    private static final long INTERVAL_MS = 125;
    private static final long MAX_AGE_MS = 3 * INTERVAL_MS;
    private static final ExecutorService COPY = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Phoenix preview glass");
        thread.setDaemon(true);
        return thread;
    });

    static final class Source {
        final Surface surface;
        final Rect crop;

        Source(Surface surface, Rect crop) {
            this.surface = surface;
            this.crop = crop;
        }
    }

    private final View owner;
    private final Supplier<Source> source;
    private final Runnable redraw;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final IntConsumer heat = this::thermalChanged;
    private final Runnable sample = this::sample;
    private boolean enabled, inFlight, unavailable;
    private int thermal, generation;
    private long lastSample;
    private Bitmap staging, image;
    private BitmapShader scene;
    private PreviewGlassOptics optics;
    private int lastResult = Integer.MIN_VALUE;

    PreviewSurfaceGlass(View owner, Supplier<Source> source, Runnable redraw) {
        this.owner = owner;
        this.source = source;
        this.redraw = redraw;
    }

    void setEnabled(boolean active) {
        active &= !unavailable && Build.VERSION.SDK_INT >= 34 && owner.isHardwareAccelerated();
        if (enabled == active) return;
        enabled = active;
        if (active) {
            thermal = LocalGlassThermal.watch(owner, heat);
            schedule(0);
        } else {
            LocalGlassThermal.unwatch(heat);
            main.removeCallbacks(sample);
            forget();
            if (!inFlight) staging = null;
        }
    }

    void forget() {
        generation++;
        if (scene != null) {
            image = null;
            scene = null;
            optics = null;
            redraw.run();
        }
    }

    private void thermalChanged(int status) {
        thermal = status;
        main.removeCallbacks(sample);
        if (status >= PowerManager.THERMAL_STATUS_MODERATE) forget();
        else if (enabled) schedule(0);
    }

    private void schedule(long delay) {
        if (enabled && thermal < PowerManager.THERMAL_STATUS_MODERATE) main.postDelayed(sample, delay);
    }

    private void sample() {
        if (scene != null && SystemClock.uptimeMillis() - lastSample >= MAX_AGE_MS) forget();
        Source input;
        try {
            input = source.get();
        } catch (RuntimeException | LinkageError rejected) {
            unavailable("source", rejected);
            return;
        }
        if (input == null) {
            if (scene != null || inFlight) forget();
            schedule(INTERVAL_MS);
            return;
        }
        if (inFlight) {
            schedule(INTERVAL_MS);
            return;
        }
        Rect crop = input.crop;
        float factor = Math.min(1f, (float) MAX_EDGE / Math.max(crop.width(), crop.height()));
        int width = Math.max(1, Math.round(crop.width() * factor));
        int height = Math.max(1, Math.round(crop.height() * factor));
        if (staging == null || staging.getWidth() != width || staging.getHeight() != height) {
            staging = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        }
        int epoch = generation;
        inFlight = true;
        Bitmap buffer = staging;
        COPY.execute(() -> {
            try {
                PixelCopy.request(PixelCopy.Request.Builder.ofSurface(input.surface)
                        .setSourceRect(crop).setDestinationBitmap(buffer).build(), COPY, result -> readCopy(epoch, buffer, result));
            } catch (IllegalArgumentException lostSurface) {
                main.post(() -> completed(epoch, PixelCopy.ERROR_SOURCE_INVALID, null));
            } catch (RuntimeException | LinkageError rejected) {
                main.post(() -> copyFailed(epoch, rejected));
            }
        });
        schedule(INTERVAL_MS);
    }

    private void readCopy(int epoch, Bitmap buffer, PixelCopy.Result result) {
        try {
            int status = result.getStatus();
            Bitmap frame = status == PixelCopy.SUCCESS ? buffer.copy(Bitmap.Config.ARGB_8888, false) : null;
            main.post(() -> completed(epoch, status, frame));
        } catch (RuntimeException | LinkageError rejected) {
            main.post(() -> copyFailed(epoch, rejected));
        }
    }

    private void copyFailed(int epoch, Throwable cause) {
        inFlight = false;
        if (epoch == generation) unavailable("copy", cause);
        else if (!enabled) staging = null;
    }

    private void unavailable(String stage, Throwable cause) {
        Log.w("PhoenixPreviewGlass", "fallback stage=" + stage, cause);
        unavailable = true;
        setEnabled(false);
    }

    private void completed(int epoch, int status, Bitmap frame) {
        inFlight = false;
        if (!enabled) {
            staging = null;
            return;
        }
        if (epoch != generation) return;
        if (status != lastResult) {
            Log.i("PhoenixPreviewGlass", "surface pixel copy status=" + status);
            lastResult = status;
        }
        if (frame == null) {
            if (scene != null) forget();
            return;
        }
        image = frame;
        scene = new BitmapShader(frame, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        scene.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        lastSample = SystemClock.uptimeMillis();
        redraw.run();
    }

    boolean draw(Canvas canvas, RectF preview, RectF region, float radius, float density, float depth,
                 float alpha, boolean rim) {
        if (scene == null || !canvas.isHardwareAccelerated() || preview.isEmpty() || region.isEmpty()
                || depth <= 0 || alpha <= 0 || SystemClock.uptimeMillis() - lastSample >= MAX_AGE_MS) return false;
        try {
            if (optics == null) optics = new PreviewGlassOptics();
            optics.draw(canvas, scene, image.getWidth(), image.getHeight(), preview, region,
                    radius, density, depth, alpha, rim);
            return true;
        } catch (RuntimeException | LinkageError rejected) {
            unavailable("shader", rejected);
            return false;
        }
    }
}
