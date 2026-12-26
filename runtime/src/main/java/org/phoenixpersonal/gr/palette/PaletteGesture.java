package org.phoenixpersonal.gr.palette;

import org.phoenixpersonal.gr.color.ColorParams;

/** Touch coordinates enter here once. Positive Y means deeper tone in the shared model. */
final class PaletteGesture {
    interface Sink {
        ColorParams current();
        void submit(ColorParams next);
    }

    private final Sink sink;
    private final float hitRadiusSquared, slopSquared;
    private final long doubleTapMs;
    private float left, top, width, height;
    private float downX, downY, previousX, previousY;
    private long downTime, previousTap = -1;
    private boolean active, onPoint, moved, doubleTap;

    PaletteGesture(Sink sink, float hitRadius, float slop, long doubleTapMs) {
        this.sink = sink;
        hitRadiusSquared = hitRadius * hitRadius;
        slopSquared = slop * slop;
        this.doubleTapMs = doubleTapMs;
    }

    void bounds(float left, float top, float width, float height) {
        this.left = left;
        this.top = top;
        this.width = width;
        this.height = height;
    }

    void down(float x, float y, long time) {
        if (width <= 0 || height <= 0) return;
        ColorParams current = sink.current();
        float thumbX = left + current.padX() * width;
        float thumbY = top + current.padY() * height;
        active = true;
        moved = false;
        downX = x;
        downY = y;
        downTime = time;
        onPoint = distanceSquared(x, y, thumbX, thumbY) <= hitRadiusSquared;
        doubleTap = onPoint && previousTap >= 0 && time >= previousTap && time - previousTap <= doubleTapMs
                && distanceSquared(x, y, previousX, previousY) <= hitRadiusSquared;
        if (!onPoint) submit(x, y);
    }

    void move(float x, float y) {
        if (!active) return;
        if (!moved && distanceSquared(x, y, downX, downY) > slopSquared) moved = true;
        if (moved || !onPoint) submit(x, y);
    }

    void up(float x, float y, long time) {
        if (!active) return;
        move(x, y);
        active = false;
        if (!moved && onPoint && time >= downTime && time - downTime <= doubleTapMs) {
            if (doubleTap) {
                sink.submit(sink.current().resetPad());
                previousTap = -1;
            } else {
                previousX = x;
                previousY = y;
                previousTap = time;
            }
        } else {
            previousTap = -1;
        }
    }

    void cancel() {
        active = false;
        previousTap = -1;
    }

    private void submit(float x, float y) {
        float nextX = Math.max(0, Math.min(1, (x - left) / width));
        float nextY = Math.max(0, Math.min(1, (y - top) / height));
        ColorParams current = sink.current();
        if (nextX != current.padX() || nextY != current.padY()) sink.submit(current.withPad(nextX, nextY));
    }

    private static float distanceSquared(float x, float y, float x2, float y2) {
        float dx = x - x2;
        float dy = y - y2;
        return dx * dx + dy * dy;
    }
}
