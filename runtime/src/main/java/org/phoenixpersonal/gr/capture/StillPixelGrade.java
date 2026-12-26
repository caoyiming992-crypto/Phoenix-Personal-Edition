package org.phoenixpersonal.gr.capture;

import java.io.IOException;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.color.LutCompiler;

/** A worker-confined evaluator built from one accepted recipe. All three modes use display sRGB. */
abstract class StillPixelGrade {
    static final int FAST = 0, BALANCED = 1, PRECISE = 2;
    private final int strength;

    private StillPixelGrade(int strength) { this.strength = strength; }

    final void row(int[] pixels) {
        apply(pixels, pixels.length);
    }

    final void apply(int[] pixels, int length) {
        for (int x = 0; x < length; x++) {
            pixels[x] = pixel(pixels[x]);
        }
    }

    final int pixel(int argb) { return LutCompiler.mix(argb, full(argb), strength); }

    abstract int full(int pixel);

    static StillPixelGrade prepare(ColorRecipe recipe, int quality, PaletteAtlas.Base base) throws IOException {
        if (quality == PRECISE) {
            LutCompiler.Reference transform = new LutCompiler.Reference(recipe.params, recipe.baseLutId == null ? null : base.load());
            return new StillPixelGrade(recipe.strengthPercent) {
                final double[] rgb = new double[3];
                @Override int full(int pixel) { return transform.applyRgb8(pixel, rgb); }
            };
        }
        PaletteAtlas atlas = PaletteAtlas.prepare(recipe, base);
        if (quality == FAST) return new Tetrahedral(recipe.strengthPercent, atlas);
        LutCompiler.Rgb8Sampler sample = atlas.rgb8Sampler();
        return new StillPixelGrade(recipe.strengthPercent) {
            @Override int full(int pixel) { return sample.sample(pixel); }
        };
    }

    /** Four vertices of the enclosing tetrahedron. Weights are exact multiples of 1/255 for RGB8 input. */
    private static final class Tetrahedral extends StillPixelGrade {
        private static final int[] LOW = new int[256], FRACTION = new int[256], BLUE = new int[256], BLUE_STEP = new int[256];
        static {
            for (int i = 0; i < 256; i++) {
                int v = i * 63;
                LOW[i] = v / 255;
                FRACTION[i] = v % 255;
                BLUE[i] = blueOffset(LOW[i]);
                BLUE_STEP[i] = blueOffset(Math.min(63, LOW[i] + 1)) - BLUE[i];
            }
        }
        private final PaletteAtlas atlas;
        Tetrahedral(int strength, PaletteAtlas atlas) { super(strength); this.atlas = atlas; }
        private static int blueOffset(int index) { return (index >> 3) * 32768 + (index & 7) * 64; }
        @Override int full(int color) {
            int r = color >>> 16 & 255, g = color >>> 8 & 255, b = color & 255;
            int offset = BLUE[b] + LOW[g] * 512 + LOW[r];
            int dr = r == 255 ? 0 : 1, dg = g == 255 ? 0 : 512, db = BLUE_STEP[b];
            int rf = FRACTION[r], gf = FRACTION[g], bf = FRACTION[b];
            if (rf >= gf) {
                if (gf >= bf) return interpolate(offset, dr, dg, db, rf, gf, bf);
                if (rf >= bf) return interpolate(offset, dr, db, dg, rf, bf, gf);
                return interpolate(offset, db, dr, dg, bf, rf, gf);
            }
            if (rf >= bf) return interpolate(offset, dg, dr, db, gf, rf, bf);
            if (gf >= bf) return interpolate(offset, dg, db, dr, gf, bf, rf);
            return interpolate(offset, db, dg, dr, bf, gf, rf);
        }
        private int interpolate(int origin, int a, int b, int c, int hi, int mid, int lo) {
            long value = lanes(atlas.node(origin)) * (255 - hi)
                    + lanes(atlas.node(origin + a)) * (hi - mid)
                    + lanes(atlas.node(origin + a + b)) * (mid - lo)
                    + lanes(atlas.node(origin + a + b + c)) * lo;
            // Maximum lane sum is 255*255. No carry crosses the 16-bit channel boundary.
            return 0xff000000 | rounded(value >>> 32) << 16 | rounded(value >>> 16) << 8 | rounded(value);
        }
        private static long lanes(int p) {
            return ((long)(p & 0xff0000) << 16) | ((long)(p & 0xff00) << 8) | (p & 255);
        }
        private static int rounded(long v) { return ((int)(v & 65535) + 127) / 255; }
    }
}
