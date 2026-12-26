package org.phoenixpersonal.gr.palette;

import android.os.Build;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.View;
import java.util.function.BooleanSupplier;

/** A discrete feedback cue for continuous controls. The camera recipe never uses these bins. */
final class PaletteHaptics {
    private static final long MIN_INTERVAL_MS = 45;
    private final BooleanSupplier allowed;
    private long nextCue;
    private int cell, landmark;

    PaletteHaptics(BooleanSupplier allowed) { this.allowed = allowed; }

    void press(View source, float x, float y) {
        cell = cell(x, y);
        landmark = landmark(x, y);
        pulse(source, HapticFeedbackConstants.GESTURE_START);
    }

    void move(View source, float x, float y) {
        int nextCell = cell(x, y);
        int nextLandmark = landmark(x, y);
        boolean reached = nextLandmark != 0 && nextLandmark != landmark;
        boolean crossed = nextCell != cell;
        landmark = nextLandmark;
        cell = nextCell;
        if (reached) selection(source);
        else if (crossed) lightTick(source);
    }

    void strength(View source, int previous, int current) {
        if (previous == current) return;
        if (current == 0 || current == 100) selection(source);
        else if (previous / 10 != current / 10) lightTick(source);
    }

    void selection(View source) {
        pulse(source, Build.VERSION.SDK_INT >= 34 ? HapticFeedbackConstants.SEGMENT_TICK
                : HapticFeedbackConstants.CLOCK_TICK);
    }

    private void lightTick(View source) {
        if (Build.VERSION.SDK_INT >= 34) pulse(source, HapticFeedbackConstants.SEGMENT_FREQUENT_TICK);
    }

    private void pulse(View source, int type) {
        long now = SystemClock.uptimeMillis();
        if (now < nextCue) return;
        nextCue = now + MIN_INTERVAL_MS;
        if (source.isHapticFeedbackEnabled() && allowed.getAsBoolean()) source.performHapticFeedback(type);
    }

    private static int cell(float x, float y) {
        return Math.min(7, (int)(x * 8)) + 8 * Math.min(7, (int)(y * 8));
    }

    private static int landmark(float x, float y) {
        if (Math.abs(x - .5f) < .055f && Math.abs(y - .5f) < .055f) return 1;
        int edges = (x <= .018f ? 2 : x >= .982f ? 4 : 0)
                | (y <= .018f ? 8 : y >= .982f ? 16 : 0);
        return edges;
    }
}
