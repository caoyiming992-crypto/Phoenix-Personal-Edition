package org.phoenixpersonal.gr.palette;

/** Shared surface colors and contour. Geometry is independent of the drawing backend. */
final class PaletteGlassStyle {
    static final float CORNER_DP = 41;
    static final float SHADE_WIDTH_DP = 5;
    static final float SHINE_WIDTH_DP = 1.2f;
    static final int SOLID = 0xff1b2420;
    static final int TOP = 0xf029362e;
    static final int BOTTOM = 0xfa152019;
    static final int SHINE_TOP = 0x50fffaf8;
    static final int SHINE_BOTTOM = 0x16f2f2f2;
    static final int SHADE_TOP = 0x0b000000;
    static final int SHADE_BOTTOM = 0x42000000;
    static final int SELECTION = 0x41cde4d7;

    interface Contour {
        void move(float x, float y);
        void line(float x, float y);
        void cubic(float x1, float y1, float x2, float y2, float x, float y);
        void close();
    }

    private PaletteGlassStyle() {}

    static void trace(Contour path, float l, float t, float r, float b, float maxCorner) {
        float corner = Math.min(maxCorner, Math.max(0, Math.min(r - l, b - t) * .5f));
        path.move(l + corner, t);
        corner(path, r, t, corner, 0, 0, corner);
        corner(path, r, b, 0, corner, -corner, 0);
        corner(path, l, b, -corner, 0, 0, -corner);
        corner(path, l, t, 0, -corner, corner, 0);
        path.close();
    }

    private static void corner(Contour path, float x, float y, float ax, float ay, float bx, float by) {
        path.line(x - ax, y - ay);
        // The paired curves share a diagonal tangent; their straight ends have zero curvature.
        path.cubic(x - .76f * ax, y - .76f * ay, x - .52f * ax, y - .52f * ay,
                x + .26f * (bx - ax), y + .26f * (by - ay));
        path.cubic(x + .52f * bx, y + .52f * by, x + .76f * bx, y + .76f * by, x + bx, y + by);
    }
}
