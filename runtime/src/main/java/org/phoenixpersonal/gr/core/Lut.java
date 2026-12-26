package org.phoenixpersonal.gr.core;

/** Applies a display-encoded sRGB 64-cube in the Phoenix 512x512 atlas format. */
public final class Lut {
    private static final int ATLAS_WIDTH = 512;
    private static final int LAST_NODE = 63;
    private static final int RGB_MAX = 255;
    private static final long CUBE_SCALE = 255L * 255 * 255;
    private static final long BLEND_SCALE = CUBE_SCALE * 100;

    private Lut() { }

    /** Modifies the photo pixels in place, preserving their original alpha. */
    public static void apply(int[] argb, int[] atlas, int percent) {
        if (argb == null || percent < 0 || percent > 100) throw new IllegalArgumentException("Invalid LUT input or strength");
        if (percent == 0) return;
        if (atlas == null || atlas.length != ATLAS_WIDTH * ATLAS_WIDTH || atlas == argb) {
            throw new IllegalArgumentException("Expected a separate 512x512 LUT atlas");
        }
        long sourceWeight = CUBE_SCALE * (100 - percent);
        for (int i = 0; i < argb.length; i++) {
            int color = argb[i];
            int r = (color >>> 16) & RGB_MAX;
            int g = (color >>> 8) & RGB_MAX;
            int b = color & RGB_MAX;
            // Coordinates and weights stay exact in integer units of 1/255 lattice cell.
            int rPosition = r * LAST_NODE;
            int gPosition = g * LAST_NODE;
            int bPosition = b * LAST_NODE;
            int r0 = rPosition / RGB_MAX;
            int g0 = gPosition / RGB_MAX;
            int b0 = bPosition / RGB_MAX;
            int rOffset = r0 < LAST_NODE ? 1 : 0;
            int gOffset = g0 < LAST_NODE ? ATLAS_WIDTH : 0;
            int b1 = Math.min(b0 + 1, LAST_NODE);
            int p0 = blueSlice(b0) + g0 * ATLAS_WIDTH + r0;
            int p1 = blueSlice(b1) + g0 * ATLAS_WIDTH + r0;
            int c000 = atlas[p0];
            int c100 = atlas[p0 + rOffset];
            int c010 = atlas[p0 + gOffset];
            int c110 = atlas[p0 + gOffset + rOffset];
            int c001 = atlas[p1];
            int c101 = atlas[p1 + rOffset];
            int c011 = atlas[p1 + gOffset];
            int c111 = atlas[p1 + gOffset + rOffset];
            int rf = rPosition % RGB_MAX;
            int gf = gPosition % RGB_MAX;
            int bf = bPosition % RGB_MAX;
            int red = blend(r, 16, c000, c100, c010, c110, c001, c101, c011, c111, rf, gf, bf, sourceWeight, percent);
            int green = blend(g, 8, c000, c100, c010, c110, c001, c101, c011, c111, rf, gf, bf, sourceWeight, percent);
            int blue = blend(b, 0, c000, c100, c010, c110, c001, c101, c011, c111, rf, gf, bf, sourceWeight, percent);
            argb[i] = (color & 0xff000000) | (red << 16) | (green << 8) | blue;
        }
    }

    private static int blueSlice(int blue) {
        return (blue / 8) * 64 * ATLAS_WIDTH + (blue % 8) * 64;
    }

    private static int blend(int source, int shift, int c000, int c100, int c010, int c110,
                             int c001, int c101, int c011, int c111, int rf, int gf, int bf,
                             long sourceWeight, int percent) {
        int bottom = gPlane(shift, c000, c100, c010, c110, rf, gf);
        int top = gPlane(shift, c001, c101, c011, c111, rf, gf);
        long target = (long) bottom * (RGB_MAX - bf) + (long) top * bf;
        return (int) ((sourceWeight * source + target * percent + BLEND_SCALE / 2) / BLEND_SCALE);
    }

    private static int gPlane(int shift, int c00, int c10, int c01, int c11, int rf, int gf) {
        int lo = ((c00 >>> shift) & RGB_MAX) * (RGB_MAX - rf) + ((c10 >>> shift) & RGB_MAX) * rf;
        int hi = ((c01 >>> shift) & RGB_MAX) * (RGB_MAX - rf) + ((c11 >>> shift) & RGB_MAX) * rf;
        return lo * (RGB_MAX - gf) + hi * gf;
    }
}
