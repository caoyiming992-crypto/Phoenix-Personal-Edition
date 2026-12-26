package org.phoenixpersonal.gr.color;

/**
 * Composes a display-encoded sRGB look into the same 8x8-tile 64-cube as PE02.
 * Red increases along columns, green down rows and blue across tiles, then down.
 * The atlas represents 100% of the look. The native consumer owns the single strength mix.
 */
public final class LutCompiler {
    public static final int EDGE = 64;
    public static final int SIZE = 512;
    public static final int PIXELS = SIZE * SIZE;

    private static final int LAST_NODE = EDGE - 1;
    private static final int MAX = 255;
    private static final int ENCODE_STEPS = 4096;
    private static final double[] BASE_LINEAR = linearLevels(MAX);
    private static final double[] GRID_LINEAR = linearLevels(LAST_NODE);
    private static final int[] GRID_BYTE = gridBytes();
    private static final double[] ENCODE_BOUNDARY = encodeBoundaries();
    private static final byte[] ENCODE_BYTE = encodeByteTable();

    private LutCompiler() { }

    /**
     * Returns a new opaque atlas for a nonneutral recipe. The optional base is sampled first.
     * A neutral recipe preserves a supplied base byte for byte and owns its returned copy.
     */
    public static int[] bake64(ColorParams params, int[] baseArgb) {
        return bake64(params, baseArgb, null);
    }

    /** Exact, recipe-independent input coordinates for repeated edits of a single verified base. */
    public static final class PreparedInput {
        private int[] base;
        private final double[] lab = new double[PIXELS * 3];

        public PreparedInput(int[] baseArgb) { this(baseArgb,null); }
        public PreparedInput(int[] baseArgb, java.util.concurrent.Executor helper) { replaceBase(baseArgb,helper); }
        public void replaceBase(int[] baseArgb) { replaceBase(baseArgb,null); }
        public void replaceBase(int[] baseArgb, java.util.concurrent.Executor helper) {
            if (baseArgb == null) {
                base = null;
            } else {
                checkAtlas(baseArgb);
                if (base == null) base = new int[PIXELS];
                System.arraycopy(baseArgb, 0, base, 0, PIXELS);
            }
            rows(helper,this::coordinates);
        }

        private void coordinates(int from,int to) {
            for (int address=from*SIZE; address<to*SIZE; address++) {
                if (base == null) {
                    int x = address % SIZE;
                    int y = address / SIZE;
                    ColorTransform.toLab(GRID_LINEAR[x % EDGE], GRID_LINEAR[y % EDGE],
                            GRID_LINEAR[(y / EDGE) * (SIZE / EDGE) + x / EDGE], lab, address * 3);
                } else {
                    int color = base[address];
                    ColorTransform.toLab(BASE_LINEAR[color >>> 16 & MAX], BASE_LINEAR[color >>> 8 & MAX],
                            BASE_LINEAR[color & MAX], lab, address * 3);
                }
            }
        }

        public int[] bake(ColorParams params) { return bake64(params, base, lab); }

        /** All helpers finish before the single atlas owner may replace the coordinates. */
        public int[] bake(ColorParams params, java.util.concurrent.Executor helper) {
            if (helper == null || params.isNeutral()) return bake(params);
            int[] pixels = new int[PIXELS];
            ColorTransform transform = new ColorTransform(params);
            rows(helper,(from,to) -> bakeRows(transform,base,lab,pixels,from,to));
            return pixels;
        }

        private interface Rows { void fill(int from,int to); }
        private static void rows(java.util.concurrent.Executor helper, Rows range) {
            if (helper == null) { range.fill(0,SIZE); return; }
            // The caller also drains tiles. A busy preset decoder cannot strand a quarter of the cube.
            java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();
            Runnable drain = () -> {
                for(int row; (row=next.getAndAdd(32))<SIZE;) range.fill(row,row+32);
            };
            java.util.concurrent.CompletableFuture<?>[] jobs = new java.util.concurrent.CompletableFuture<?>[3];
            for(int i=0;i<jobs.length;i++) jobs[i]=java.util.concurrent.CompletableFuture.runAsync(drain,helper);
            try { drain.run(); }
            finally { java.util.concurrent.CompletableFuture.allOf(jobs).join(); }
        }
    }

    private static int[] bake64(ColorParams params, int[] baseArgb, double[] lab) {
        if (params == null) throw new IllegalArgumentException("Missing color parameters");
        if (baseArgb != null) checkAtlas(baseArgb);
        boolean neutral = params.isNeutral();
        if (neutral && baseArgb != null) return baseArgb.clone();
        int[] atlas = new int[PIXELS];
        bakeRows(neutral ? null : new ColorTransform(params), baseArgb, lab, atlas, 0, SIZE);
        return atlas;
    }

    private static void bakeRows(ColorTransform transform, int[] baseArgb, double[] lab, int[] atlas, int from, int to) {
        double[] rgb = new double[3];
        for (int y = from; y < to; y++) {
            int g = y % EDGE;
            int bTile = (y / EDGE) * (SIZE / EDGE);
            for (int x = 0; x < SIZE; x++) {
                int r = x % EDGE;
                int b = bTile + x / EDGE;
                int address = y * SIZE + x;
                if (transform == null) {
                    atlas[address] = pack(GRID_BYTE[r], GRID_BYTE[g], GRID_BYTE[b]);
                    continue;
                }
                // A prepared edit needs no RGB lookup unless the node is unchanged.
                int k = address * 3;
                if (lab == null || !transform.transformLab(lab[k], lab[k + 1], lab[k + 2], rgb)) {
                    int base = baseArgb == null ? 0 : baseArgb[address];
                    rgb[0] = baseArgb == null ? GRID_LINEAR[r] : BASE_LINEAR[base >>> 16 & MAX];
                    rgb[1] = baseArgb == null ? GRID_LINEAR[g] : BASE_LINEAR[base >>> 8 & MAX];
                    rgb[2] = baseArgb == null ? GRID_LINEAR[b] : BASE_LINEAR[base & MAX];
                    if (lab == null) transform.transformLinear(rgb[0], rgb[1], rgb[2], rgb);
                }
                if (transform.hasRgbCurves()) {
                    transform.encode(rgb);
                    atlas[address] = pack(quantize(rgb[0]), quantize(rgb[1]), quantize(rgb[2]));
                } else {
                    atlas[address] = pack(byteFromLinear(rgb[0]), byteFromLinear(rgb[1]), byteFromLinear(rgb[2]));
                }
            }
        }
    }

    /**
     * Returns the immutable curve evaluator for display or inspection. The luma curve uses Oklab L.
     * The three channel curves use display-encoded sRGB. Inputs and outputs range from zero to one.
     */
    public static java.util.function.DoubleUnaryOperator curve(ColorParams params, int channel) {
        if (params == null) throw new IllegalArgumentException("Missing color parameters");
        return ColorTransform.curveEvaluator(params, channel);
    }

    /** Continuous CPU reference for off-grid evaluation, holding a private copy of the optional base. */
    public static final class Reference {
        private final int[] base;
        private final ColorTransform transform;

        public Reference(ColorParams params, int[] baseArgb) {
            if (params == null) throw new IllegalArgumentException("Missing color parameters");
            if (baseArgb != null) checkAtlas(baseArgb);
            base = baseArgb == null ? null : baseArgb.clone();
            transform = params.isNeutral() ? null : new ColorTransform(params);
        }

        /** Writes normalized display-encoded sRGB channels into the caller's output array. */
        public void apply(double r, double g, double b, double[] rgb) {
            checkSample(r, g, b, rgb);
            if (base == null) {
                rgb[0] = r;
                rgb[1] = g;
                rgb[2] = b;
            } else {
                sample(base, r, g, b, rgb);
            }
            if (transform == null) return;
            transform.transformLinear(ColorTransform.toLinear(rgb[0]), ColorTransform.toLinear(rgb[1]),
                    ColorTransform.toLinear(rgb[2]), rgb);
            transform.encode(rgb);
        }

        /** Exact RGB8 still evaluator. Fractional base LUT output stays full precision before the tone model. */
        public int applyRgb8(int pixel, double[] rgb) {
            int r = pixel >>> 16 & MAX, g = pixel >>> 8 & MAX, b = pixel & MAX;
            if (base == null) {
                if (transform == null) return pixel;
                transform.transformLinear(BASE_LINEAR[r], BASE_LINEAR[g], BASE_LINEAR[b], rgb);
            } else {
                sample(base, r / 255.0, g / 255.0, b / 255.0, rgb);
                if (transform == null) return pack(quantize(rgb[0]), quantize(rgb[1]), quantize(rgb[2]));
                transform.transformLinear(ColorTransform.toLinear(rgb[0]), ColorTransform.toLinear(rgb[1]),
                        ColorTransform.toLinear(rgb[2]), rgb);
            }
            if (transform.hasRgbCurves()) {
                transform.encode(rgb);
                return pack(quantize(rgb[0]), quantize(rgb[1]), quantize(rgb[2]));
            }
            return pack(byteFromLinear(rgb[0]), byteFromLinear(rgb[1]), byteFromLinear(rgb[2]));
        }
    }

    /** Evaluates the baked atlas with full-precision trilinear sampling, before strength mixing. */
    public static void sample64(int[] atlas, double r, double g, double b, double[] rgb) {
        checkAtlas(atlas);
        checkSample(r, g, b, rgb);
        sample(atlas, r, g, b, rgb);
    }

    /** Construct once per atlas for exact trilinear sampling of display-encoded RGB8 pixels. */
    public static final class Rgb8Sampler {
        private static final int WEIGHT = 255 * 255 * 255;
        private static final int[] LOW = new int[256], FRACTION = new int[256];
        private static final int[] BLUE = new int[256], BLUE_STEP = new int[256];

        static {
            for (int code = 0; code <= MAX; code++) {
                int scaled = code * LAST_NODE;
                LOW[code] = scaled / MAX;
                FRACTION[code] = scaled % MAX;
                BLUE[code] = blueTile(LOW[code]);
                BLUE_STEP[code] = blueTile(Math.min(LOW[code] + 1, LAST_NODE)) - BLUE[code];
            }
        }

        private final int[] atlas;

        public Rgb8Sampler(int[] immutableAtlas) {
            checkAtlas(immutableAtlas);
            atlas = immutableAtlas;
        }

        public int sample(int pixel) {
            int r = pixel >>> 16 & MAX, g = pixel >>> 8 & MAX, b = pixel & MAX;
            int dr = r == MAX ? 0 : 1, dg = g == MAX ? 0 : SIZE;
            int left = BLUE[b] + LOW[g] * SIZE + LOW[r], right = left + BLUE_STEP[b];
            int n000 = atlas[left], n100 = atlas[left + dr];
            int n010 = atlas[left + dg], n110 = atlas[left + dg + dr];
            int n001 = atlas[right], n101 = atlas[right + dr];
            int n011 = atlas[right + dg], n111 = atlas[right + dg + dr];
            int rf = FRACTION[r], gf = FRACTION[g], bf = FRACTION[b];
            int rr = MAX - rf, gr = MAX - gf, br = MAX - bf;
            // R and B each occupy 32 bits. Their complete weighted sums are <= 255^4.
            long low = (lanes(n000) * rr + lanes(n100) * rf) * gr + (lanes(n010) * rr + lanes(n110) * rf) * gf;
            long high = (lanes(n001) * rr + lanes(n101) * rf) * gr + (lanes(n011) * rr + lanes(n111) * rf) * gf;
            long paired = low * br + high * bf;
            int greenLow = (green(n000) * rr + green(n100) * rf) * gr + (green(n010) * rr + green(n110) * rf) * gf;
            int greenHigh = (green(n001) * rr + green(n101) * rf) * gr + (green(n011) * rr + green(n111) * rf) * gf;
            long greenWeighted = Integer.toUnsignedLong(greenLow * br + greenHigh * bf);
            return pack(rounded(paired >>> 32), rounded(greenWeighted), rounded(paired & 0xffffffffL));
        }

        private static long lanes(int pixel) {
            return ((long) (pixel >>> 16 & MAX) << 32) | (pixel & MAX);
        }

        private static int green(int pixel) { return pixel >>> 8 & MAX; }
        private static int rounded(long value) { return (int) ((value + WEIGHT / 2) / WEIGHT); }
    }

    /** sRGB byte mix for tools and tests. Preserves the input alpha. */
    public static int mix(int originalArgb, int lookArgb, int percent) {
        if (percent < 0 || percent > 100) throw new IllegalArgumentException("Strength must be in [0, 100]");
        if (percent == 0) return originalArgb;
        int red = mixByte(originalArgb >>> 16 & MAX, lookArgb >>> 16 & MAX, percent);
        int green = mixByte(originalArgb >>> 8 & MAX, lookArgb >>> 8 & MAX, percent);
        int blue = mixByte(originalArgb & MAX, lookArgb & MAX, percent);
        return (originalArgb & 0xff000000) | (red << 16) | (green << 8) | blue;
    }

    private static int mixByte(int from, int to, int percent) {
        return (from * (100 - percent) + to * percent + 50) / 100;
    }

    private static void checkAtlas(int[] atlas) {
        if (atlas == null || atlas.length != PIXELS) {
            throw new IllegalArgumentException("Expected a 512x512 LUT atlas");
        }
    }

    private static void checkSample(double r, double g, double b, double[] out) {
        if (!(0 <= r && r <= 1 && 0 <= g && g <= 1 && 0 <= b && b <= 1) || out == null || out.length < 3) {
            throw new IllegalArgumentException("Expected three normalized display sRGB channels and an RGB output");
        }
    }

    private static void sample(int[] atlas, double r, double g, double b, double[] rgb) {
        double rf = r * LAST_NODE;
        double gf = g * LAST_NODE;
        double bf = b * LAST_NODE;
        int r0 = (int) rf;
        int g0 = (int) gf;
        int b0 = (int) bf;
        int strideR = r0 < LAST_NODE ? 1 : 0;
        int strideG = g0 < LAST_NODE ? SIZE : 0;
        int p0 = blueTile(b0) + g0 * SIZE + r0;
        int p1 = blueTile(Math.min(b0 + 1, LAST_NODE)) + g0 * SIZE + r0;
        rf -= r0;
        gf -= g0;
        bf -= b0;
        for (int i = 0; i < 3; i++) {
            int shift = 16 - (i * 8);
            double low = plane(atlas, p0, strideG, strideR, shift, rf, gf);
            double high = plane(atlas, p1, strideG, strideR, shift, rf, gf);
            rgb[i] = (low + (high - low) * bf) / MAX;
        }
    }

    private static int blueTile(int b) {
        int tiles = SIZE / EDGE;
        return (b / tiles) * EDGE * SIZE + (b % tiles) * EDGE;
    }

    private static double plane(int[] atlas, int p, int strideG, int strideR, int shift, double r, double g) {
        int c00 = atlas[p] >>> shift & MAX;
        int c10 = atlas[p + strideR] >>> shift & MAX;
        int c01 = atlas[p + strideG] >>> shift & MAX;
        int c11 = atlas[p + strideG + strideR] >>> shift & MAX;
        double lo = c00 + (c10 - c00) * r;
        double hi = c01 + (c11 - c01) * r;
        return lo + (hi - lo) * g;
    }

    private static double[] linearLevels(int max) {
        double[] levels = new double[max + 1];
        for (int i = 0; i <= max; i++) levels[i] = ColorTransform.toLinear((double) i / max);
        return levels;
    }

    private static int[] gridBytes() {
        int[] bytes = new int[EDGE];
        for (int i = 0; i <= LAST_NODE; i++) bytes[i] = quantize((double) i / LAST_NODE);
        return bytes;
    }

    private static double[] encodeBoundaries() {
        double[] boundaries = new double[MAX];
        for (int i = 0; i < MAX; i++) boundaries[i] = ColorTransform.toLinear((i + .5) / MAX);
        return boundaries;
    }

    private static byte[] encodeByteTable() {
        byte[] table = new byte[ENCODE_STEPS];
        for (int i = 0; i < table.length; i++) {
            table[i] = (byte) quantize(ColorTransform.toEncoded((double) i / ENCODE_STEPS));
        }
        return table;
    }

    private static int byteFromLinear(double value) {
        if (value <= 0) return 0;
        if (value >= 1) return MAX;
        // One cell is narrower than the smallest threshold interval. Check its single possible crossover.
        int lower = ENCODE_BYTE[(int) (value * ENCODE_STEPS)] & MAX;
        return lower < MAX && value >= ENCODE_BOUNDARY[lower] ? lower + 1 : lower;
    }

    private static int quantize(double encoded) {
        return (int) Math.round(encoded * MAX);
    }

    private static int pack(int red, int green, int blue) {
        return 0xff000000 | (red << 16) | (green << 8) | blue;
    }
}
