package org.phoenixpersonal.gr.palette;

/** One page per native recognizer stream. The native gesture detector owns taps and scale. */
public final class PreviewSwipe {
    private long stream = -1;
    private float startX, startY, currentX, currentY, slop;
    private boolean candidate, horizontal;
    private long sampleTime;
    private float sampleSpeed;

    public void down(long id, float x, float y, float touchSlop, boolean eligible) {
        if (stream == id) return;
        stream = id;
        currentX = startX = x;
        currentY = startY = y;
        slop = Math.max(1, touchSlop);
        sampleTime = id;
        sampleSpeed = 0;
        candidate = eligible;
        horizontal = false;
    }

    public void cancel(long id) {
        if (stream == id) candidate = false;
    }

    public void move(long id, float x, float y) {
        if (stream != id) return;
        currentX = x;
        currentY = y;
    }

    public void move(long id, long at, float x, float y) {
        if (stream != id) return;
        long elapsed = at - sampleTime;
        if (elapsed > 0) {
            sampleSpeed = elapsed > 120 ? 0 : (x - currentX) / elapsed;
            sampleTime = at;
        }
        move(id, x, y);
    }

    public boolean matches(long id) { return stream == id; }

    public boolean tracking(long id) { return candidate && horizontal && stream == id; }

    public float progress(long id, float width) {
        return tracking(id) ? Math.max(-1, Math.min(1, (startX - currentX) / Math.max(1, width))) : 0;
    }

    public boolean scroll(long id) {
        if (!candidate || id != stream) return false;
        if (horizontal) return true;
        float dx = Math.abs(currentX - startX), dy = Math.abs(currentY - startY);
        if (dy >= slop && dy >= dx) candidate = false;
        if (dx >= slop && dx > 1.35f * dy) horizontal = true;
        // Android has already classified this as a scroll. Reserve an ambiguous horizontal
        // sample while waiting for direction lock, so it cannot switch the camera module.
        return horizontal || (candidate && dx >= slop && dx > dy);
    }

    public int up(long id, long eventTime, float x, float y, float width) {
        if (!candidate || id != stream) return 0;
        candidate = false;
        float dx = x - startX, travel = Math.abs(dx);
        if (!horizontal || travel <= Math.abs(y - startY)) return 0;
        float distance = Math.max(slop * 3, width * .12f);
        boolean hasSample = sampleTime > id;
        float speed = hasSample ? (eventTime - sampleTime <= 110 ? sampleSpeed : 0)
                : dx / Math.max(1L, eventTime - id);
        if (speed * dx < 0 && Math.abs(speed) >= slop / 16f && travel < width * .5f) return 0;
        boolean flick = travel >= slop * 2.5f && speed * Math.signum(dx) >= slop / 16f;
        return travel >= distance || flick ? (dx < 0 ? 1 : -1) : 0;
    }
}
