package org.phoenixpersonal.gr.palette;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.FrameMetrics;
import android.view.View;
import android.view.Window;
import java.util.function.Consumer;

/** Budget follows the app window's reported deadline, including after a display-mode change. */
final class LocalGlassDeadline {
    private final Consumer<Boolean> update;
    private Window window;
    private String ownerName;
    private Window.OnFrameMetricsAvailableListener listener;
    private int consecutive;
    private boolean limited;

    LocalGlassDeadline(Consumer<Boolean> update) { this.update = update; }

    void start(View owner) {
        Context context = owner.getContext();
        while (context instanceof ContextWrapper && !(context instanceof Activity)) {
            context = ((ContextWrapper)context).getBaseContext();
        }
        if (!(context instanceof Activity) || window != null) return;
        Window candidate = ((Activity)context).getWindow();
        try {
            listener = new Window.OnFrameMetricsAvailableListener() {
                @Override public void onFrameMetricsAvailable(Window source, FrameMetrics frame, int dropped) {
                    // Android can deliver a queued callback after detach and reattach to the same Window.
                    if (listener != this || window != source) return;
                    if (dropped != 0) consecutive = 0;
                    sample(frame.getMetric(FrameMetrics.TOTAL_DURATION), frame.getMetric(FrameMetrics.DEADLINE),
                            frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME) != 0);
                }
            };
            candidate.addOnFrameMetricsAvailableListener(listener,new Handler(Looper.getMainLooper()));
            window = candidate;
            ownerName = owner.getClass().getSimpleName();
        } catch (RuntimeException e) {
            listener = null;
            Log.w("PhoenixPaletteOptics","Window deadline unavailable",e);
        }
    }

    void sample(long elapsed,long deadline,boolean firstDraw) {
        if (firstDraw || elapsed < 0 || deadline <= 0) { consecutive = 0; return; }
        boolean exceeded = elapsed >= deadline;
        boolean comfortable = elapsed <= deadline - deadline / 4;
        consecutive = (limited ? comfortable : exceeded) ? consecutive + 1 : 0;
        if (consecutive < (limited ? 32 : 4)) return;
        consecutive = 0;
        limited = !limited;
        if (CameraUiOptions.diagnosticsEnabled()) {
            Log.i("PhoenixGlass", "windowOwner=" + ownerName + " deadlineLimited=" + limited
                    + " totalNs=" + elapsed + " deadlineNs=" + deadline);
        }
        update.accept(limited);
    }

    void stop() {
        if (window != null) {
            Window previous = window;
            window = null;
            Window.OnFrameMetricsAvailableListener retired = listener;
            listener = null;
            try { previous.removeOnFrameMetricsAvailableListener(retired); }
            catch (IllegalArgumentException | IllegalStateException e) {
                Log.w("PhoenixPaletteOptics","Window deadline listener no longer attached",e);
            }
        }
        limited = false;
        ownerName = null;
        consecutive = 0;
    }
}
