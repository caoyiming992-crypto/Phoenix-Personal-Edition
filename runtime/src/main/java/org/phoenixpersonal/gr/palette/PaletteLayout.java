package org.phoenixpersonal.gr.palette;

import java.util.function.Supplier;

/** Placement within measured camera-owned lanes. All coordinates are parent-relative pixels. */
public final class PaletteLayout {
    static final float STYLE_PARTITION_SCALE = .92f;
    public static final int TARGET_DP = 48;

    public static final class Bounds {
        public final int left, top, right, bottom;

        public Bounds(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public int width() { return right - left; }
        public int height() { return bottom - top; }

        public boolean contains(Bounds view) {
            return left <= view.left && top <= view.top && right >= view.right && bottom >= view.bottom;
        }

        public boolean intersects(Bounds view) {
            return left < view.right && right > view.left && top < view.bottom && bottom > view.top;
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Bounds)) return false;
            Bounds that = (Bounds) other;
            return left == that.left && top == that.top && right == that.right && bottom == that.bottom;
        }

        @Override public int hashCode() { return ((31 * left + top) * 31 + right) * 31 + bottom; }

        @Override public String toString() { return "[" + left + "," + top + "–" + right + "," + bottom + "]"; }
    }

    /** One source-to-display similarity transform, in root coordinates. */
    public static final class PreviewFit {
        Bounds source;
        float left, top, scale;

        void set(Bounds source, float left, float top, float scale) {
            this.source = source;
            this.left = left;
            this.top = top;
            this.scale = scale;
        }

        public float displayX(float x) { return left + (x - source.left) * scale; }
        public float displayY(float y) { return top + (y - source.top) * scale; }
        public float sourceX(float x) { return source.left + (x - left) / scale; }
        public float sourceY(float y) { return source.top + (y - top) / scale; }

        float sourceEventX(float x, float windowToRoot) { return sourceX(x + windowToRoot) - windowToRoot; }
        float sourceEventY(float y, float windowToRoot) { return sourceY(y + windowToRoot) - windowToRoot; }

        public boolean contains(float x, float y) {
            return x >= left && y >= top && x < displayX(source.right) && y < displayY(source.bottom);
        }

        public Bounds outward() {
            return new Bounds((int) Math.floor(left), (int) Math.floor(top),
                    (int) Math.ceil(displayX(source.right)), (int) Math.ceil(displayY(source.bottom)));
        }
    }

    /** Coalesce measured window/host events before the next draw. */
    static final class GeometryCache {
        private final Supplier<CameraPlacement> measure;
        private CameraPlacement value;
        private boolean dirty = true;

        GeometryCache(Supplier<CameraPlacement> measure) { this.measure = measure; }

        void invalidate() { dirty = true; }

        CameraPlacement current() {
            if (dirty) {
                dirty = false;
                value = measure.get();
            }
            return value;
        }
    }

    /** Mutable scratch state owned by the UI thread. Gesture mapping sees this exact displayed frame. */
    static final class Frame {
        final PreviewFit fit = new PreviewFit();
        int zoomX, zoomY;
        int shutterX, shutterY;
        float visibility;
        int left, top, right, bottom;

        boolean hasReveal() { return left < right && top < bottom; }

        boolean contains(float x, float y) { return x >= left && x < right && y >= top && y < bottom; }

        Bounds revealBounds() { return hasReveal() ? new Bounds(left, top, right, bottom) : null; }

        Bounds move(Bounds original) { return offset(original, zoomX, zoomY); }
    }

    public static final class CameraPlacement {
        public final Bounds trigger, settings, quick, advanced;
        final Bounds panelContainer;
        private final Bounds source;
        final Bounds shutter;
        final boolean side;

        private CameraPlacement(Bounds safe, Bounds trigger, Bounds settings, Bounds source, Bounds shutter,
                                boolean side, float density) {
            this.trigger = trigger;
            this.settings = settings;
            this.source = source;
            this.shutter = shutter;
            this.side = side;
            quick = panelContainer = safe;
            int margin = dp(8, density);
            int top = safe.top + (side ? margin : Math.round(safe.height() * .14f));
            advanced = new Bounds(safe.left + margin, top,
                    side ? safe.left + safe.width() * 2 / 3 : safe.right - margin,
                    side ? safe.bottom - margin : safe.top + safe.height() * 72 / 100);
        }

        void frameAt(float progress, Frame frame) { frameAt(progress, false, 0, frame); }

        void frameAt(float progress, boolean partitioned, int shutterPosition, Frame frame) {
            float p = Math.max(0, Math.min(1, progress));
            frame.visibility = p;
            float scale = partitioned ? STYLE_PARTITION_SCALE : 1f;
            float x = source.left + source.width() * (1 - scale) * .5f;
            float y = source.top;
            frame.fit.set(source, mix(source.left, x, p), y, mix(1, scale, p));
            frame.zoomX = frame.zoomY = 0;
            float fraction = shutterPosition == 1 ? .11f : shutterPosition == 2 ? .5f : .89f;
            float targetX = side ? quick.right - Math.max(shutter.width() * .5f, quick.width() * .075f)
                    : quick.left + quick.width() * fraction;
            float targetY = side ? quick.top + quick.height() * fraction
                    : quick.top + quick.height() * .78f;
            targetX = Math.max(quick.left + shutter.width() * .5f, Math.min(quick.right - shutter.width() * .5f, targetX));
            targetY = Math.max(quick.top + shutter.height() * .5f, Math.min(quick.bottom - shutter.height() * .5f, targetY));
            // Preserve the half-pixel center of an odd-sized OEM shutter until the final offset.
            frame.shutterX = Math.round((targetX - shutter.left - shutter.width() * .5f) * p);
            frame.shutterY = Math.round((targetY - shutter.top - shutter.height() * .5f) * p);
            frame.left = quick.left;
            frame.top = quick.top;
            frame.right = p > 0 ? quick.right : quick.left;
            frame.bottom = p > 0 ? quick.bottom : quick.top;
        }
    }

    /** Align the palette to the measured native capture row or column. */
    public static CameraPlacement camera(Bounds safe, Bounds source, Bounds topBar, Bounds shutter,
                                         Bounds gallery, Bounds flip, Bounds zoom, Bounds mode, Bounds accessory,
                                         float density, float fontScale) {
        if (!valid(safe) || !valid(source) || !valid(topBar) || !valid(shutter) || !valid(gallery)
                || !valid(flip) || !valid(zoom) || !valid(mode) || !Float.isFinite(density) || density <= 0
                || !Float.isFinite(fontScale) || fontScale <= 0) return null;
        int target = dp(TARGET_DP, density);
        Bounds capture = union(union(shutter, flip), gallery);
        int dx = centerX(flip) - centerX(shutter);
        int dy = centerY(flip) - centerY(shutter);
        boolean side = safe.width() > safe.height() && Math.abs(dy) > Math.abs(dx);
        Bounds trigger = side
                ? adjacent(safe, shutter.top, shutter.bottom, flip.top, flip.bottom, centerX(flip), target, true)
                : adjacent(safe, shutter.left, shutter.right, flip.left, flip.right, centerY(flip), target, false);
        if (trigger == null) trigger = besideCapture(safe, capture, flip, target, side);
        if (trigger == null || trigger.intersects(shutter) || trigger.intersects(gallery) || trigger.intersects(flip)
                || trigger.intersects(mode) || trigger.intersects(topBar) || trigger.intersects(zoom)
                || accessory != null && trigger.intersects(accessory)) return null;

        // The gallery-side gap is optional. Never shrink a native target to make space.
        Bounds settings = side
                ? adjacent(safe, shutter.top, shutter.bottom, gallery.top, gallery.bottom, centerX(gallery), target, true)
                : adjacent(safe, shutter.left, shutter.right, gallery.left, gallery.right, centerY(gallery), target, false);
        if (settings != null && (settings.intersects(trigger) || settings.intersects(flip)
                || settings.intersects(mode) || settings.intersects(topBar) || settings.intersects(zoom)
                || accessory != null && settings.intersects(accessory))) settings = null;
        return new CameraPlacement(safe, trigger, settings, source, shutter, side, density);
    }

    private static Bounds adjacent(Bounds safe, int shutterStart, int shutterEnd, int flipStart, int flipEnd,
                                   int cross, int size, boolean side) {
        int gapStart = flipStart >= shutterEnd ? shutterEnd : flipEnd;
        int gapEnd = flipStart >= shutterEnd ? flipStart : shutterStart;
        if (gapEnd - gapStart < size) return null;
        int start = flipStart >= shutterEnd ? gapEnd - size : gapStart;
        int crossStart = cross - size / 2;
        Bounds target = side ? new Bounds(crossStart, start, crossStart + size, start + size)
                : new Bounds(start, crossStart, start + size, crossStart + size);
        return safe.contains(target) ? target : null;
    }

    private static Bounds besideCapture(Bounds safe, Bounds capture, Bounds flip, int size, boolean side) {
        int left = side ? capture.right : centerX(flip) - size / 2;
        int top = side ? centerY(flip) - size / 2 : capture.bottom;
        Bounds target = new Bounds(left, top, left + size, top + size);
        return safe.contains(target) ? target : null;
    }

    private static Bounds union(Bounds a, Bounds b) {
        return new Bounds(Math.min(a.left, b.left), Math.min(a.top, b.top),
                Math.max(a.right, b.right), Math.max(a.bottom, b.bottom));
    }

    private static Bounds offset(Bounds a, int x, int y) {
        return new Bounds(a.left + x, a.top + y, a.right + x, a.bottom + y);
    }

    private static int centerX(Bounds a) { return a.left + a.width() / 2; }
    private static int centerY(Bounds a) { return a.top + a.height() / 2; }
    private static float mix(float a, float b, float p) { return a + (b - a) * p; }

    private PaletteLayout() {}

    private static boolean valid(Bounds input) {
        return input != null && input.width() > 0 && input.height() > 0;
    }

    private static int dp(int value, float density) { return Math.max(1, Math.round(value * density)); }
}
