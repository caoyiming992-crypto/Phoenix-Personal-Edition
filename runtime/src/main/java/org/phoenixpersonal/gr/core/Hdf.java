package org.phoenixpersonal.gr.core;

import java.util.Arrays;

/**
 * V2 hybrid highlight diffusion for unpremultiplied, display-encoded SDR sRGB.
 *
 * <p>Callers own format, color space, orientation and alpha handling. This kernel preserves
 * the alpha byte and spatial coordinates and updates the caller's array in place. It
 * allocates its working planes before replacing any image pixels. A caller should run one
 * export at a time off the UI thread and keep the original source separate from the output.
 */
public final class Hdf {
    public static final int MAX_PIXELS = 52_000_000;
    public static final int MAX_DIMENSION = 16_384;

    private static final int MAX_GRID_PIXELS = 500_000;
    private static final int ENCODE_STEPS = 65_536;
    private static final float[] LINEAR = new float[256];
    private static final float[] ENCODE_TRANSITION = new float[256];
    private static final byte[] ENCODE_UPPER = new byte[ENCODE_STEPS];

    static {
        for (int i = 0; i < 256; i++) {
            LINEAR[i] = decode(i / 255.0);
            ENCODE_TRANSITION[i] = decode((i - 0.5) / 255.0);
        }
        // Store the candidate at the upper end of each bin. Adjacent transitions
        // are farther apart than a bin, so one comparison gives nearest RGB8.
        int code = 0;
        for (int i = 0; i < ENCODE_STEPS; i++) {
            float top = (i + 1) / (float) ENCODE_STEPS;
            if (code < 255 && top >= ENCODE_TRANSITION[code + 1]) {
                code++;
            }
            ENCODE_UPPER[i] = (byte) code;
        }
    }

    private Hdf() {}

    public static boolean supportsSize(int width, int height) {
        return width > 0 && height > 0 && width <= MAX_DIMENSION && height <= MAX_DIMENSION
                && (long) width * height <= MAX_PIXELS;
    }

    public static void apply(int[] argb, int width, int height, int percent, String preset) {
        if (argb == null || argb.length != (long) width * height) {
            throw new IllegalArgumentException("HDF requires a bounded, nonempty ARGB image");
        }
        apply(argb, null, width, height, percent, preset);
    }

    /** Transfers one complete ARGB row. Implementations must copy it before returning. */
    public interface Rows {
        void read(int y, int[] argb);
        void write(int y, int[] argb);
    }

    /**
     * Builds the full-image halo from unmodified rows, then reads and replaces each row once.
     * A single row buffer is reused. Zero strength performs no row reads or writes.
     */
    public static void applyRows(int width, int height, int percent, String preset, Rows rows) {
        if (rows == null) throw new IllegalArgumentException("Expected a row source and destination");
        apply(null, rows, width, height, percent, preset);
    }

    private static void apply(int[] argb, Rows rows, int width, int height, int percent, String preset) {
        if (!supportsSize(width, height)) {
            throw new IllegalArgumentException("HDF requires a bounded, nonempty ARGB image");
        }
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("HDF strength must be between 0 and 100");
        }
        Tuning tuning = Tuning.from(preset);
        if (percent == 0) {
            return;
        }

        float amount = tuning.fraction * (percent / 100f);
        double scale = Math.min(width, height) * tuning.radius;
        double narrowSigma = .0035 * scale;
        double mediumSigma = .010 * scale;
        double wideSigma = .028 * scale;
        Size narrow = Size.forSigma(width, height, narrowSigma);
        Size medium = Size.forSigma(width, height, mediumSigma);
        Size wide = Size.forSigma(width, height, wideSigma);
        int[] buffer = rows == null ? argb : new int[width];
        float[] emitter = emit(buffer, rows, width, height, narrow, amount);
        float[] halo = new float[narrow.elements()];
        float[] horizontal = new float[narrow.elements()];
        float[] reduced = new float[medium.elements()];

        blur(emitter, halo, horizontal, narrow, width, height, narrowSigma, .50f);
        addScale(emitter, halo, reduced, horizontal, narrow, medium, width, height, mediumSigma, .35f);
        addScale(emitter, halo, reduced, horizontal, narrow, wide, width, height, wideSigma, .15f);
        if (rows == null) {
            composite(buffer, width, height, halo, narrow, amount);
        } else {
            compositeRows(buffer, rows, width, height, halo, narrow, amount);
        }
    }

    private static float decode(double code) {
        return (float) (code <= .04045 ? code / 12.92 : Math.pow((code + .055) / 1.055, 2.4));
    }

    private static int encode(float linear) {
        if (linear <= 0) {
            return 0;
        }
        if (linear >= 1) {
            return 255;
        }
        int candidate = ENCODE_UPPER[(int) (linear * ENCODE_STEPS)] & 255;
        return linear >= ENCODE_TRANSITION[candidate] ? candidate : candidate - 1;
    }

    private static float gain(float red, float green, float blue, float amount) {
        float luma = .2126f * red + .7152f * green + .0722f * blue;
        float knee = Math.max(0f, Math.min(1f, (luma - .48f) / .32f));
        float share = .06f + .94f * knee * knee * (3f - 2f * knee);
        return amount * share;
    }

    private static float[] emit(int[] argb, Rows rows, int width, int height, Size target, float amount) {
        AreaAxis xArea = new AreaAxis(width, target.width);
        AreaAxis yArea = new AreaAxis(height, target.height);
        float[] plane = new float[target.elements()];
        float[] row = new float[target.width * 3];
        for (int y = 0; y < height; y++) {
            Arrays.fill(row, 0f);
            int source = y * width;
            if (rows != null) {
                rows.read(y, argb);
                source = 0;
            }
            for (int x = 0; x < width; x++) {
                int pixel = argb[source + x];
                float red = LINEAR[(pixel >>> 16) & 255];
                float green = LINEAR[(pixel >>> 8) & 255];
                float blue = LINEAR[pixel & 255];
                float scatter = gain(red, green, blue, amount);
                int out = xArea.first[x] * 3;
                float left = scatter * xArea.weight[x];
                row[out] += red * left;
                row[out + 1] += green * left;
                row[out + 2] += blue * left;
                float right = scatter * (xArea.coverage - xArea.weight[x]);
                if (right > 0) {
                    row[out + 3] += red * right;
                    row[out + 4] += green * right;
                    row[out + 5] += blue * right;
                }
            }
            distributeRow(row, plane, yArea, y);
        }
        return plane;
    }

    private static void reduce(float[] source, float[] output, Size from, Size to) {
        AreaAxis xArea = new AreaAxis(from.width, to.width);
        AreaAxis yArea = new AreaAxis(from.height, to.height);
        float[] row = new float[to.width * 3];
        Arrays.fill(output, 0, to.elements(), 0f);
        for (int y = 0; y < from.height; y++) {
            Arrays.fill(row, 0f);
            int src = y * from.width * 3;
            for (int x = 0; x < from.width; x++, src += 3) {
                int dst = xArea.first[x] * 3;
                float left = xArea.weight[x];
                row[dst] += source[src] * left;
                row[dst + 1] += source[src + 1] * left;
                row[dst + 2] += source[src + 2] * left;
                float right = xArea.coverage - left;
                if (right > 0) {
                    row[dst + 3] += source[src] * right;
                    row[dst + 4] += source[src + 1] * right;
                    row[dst + 5] += source[src + 2] * right;
                }
            }
            distributeRow(row, output, yArea, y);
        }
    }

    private static void distributeRow(float[] row, float[] output, AreaAxis axis, int index) {
        int target = axis.first[index] * row.length;
        float near = axis.weight[index];
        for (int i = 0; i < row.length; i++) {
            output[target + i] += row[i] * near;
        }
        float far = axis.coverage - near;
        if (far > 0) {
            target += row.length;
            for (int i = 0; i < row.length; i++) {
                output[target + i] += row[i] * far;
            }
        }
    }

    private static void addScale(float[] emitter, float[] halo, float[] reduced, float[] horizontal,
                                 Size narrow, Size target, int width, int height, double sigma, float weight) {
        float[] input = emitter;
        if (narrow.width != target.width || narrow.height != target.height) {
            reduce(emitter, reduced, narrow, target);
            input = reduced;
        }
        blur(input, reduced, horizontal, target, width, height, sigma, weight);
        SampleAxis sx = new SampleAxis(narrow.width, target.width);
        SampleAxis sy = new SampleAxis(narrow.height, target.height);
        int out = 0;
        for (int y = 0; y < narrow.height; y++) {
            int top = sy.first[y] * target.width * 3;
            int bottom = sy.second[y] * target.width * 3;
            float fy = sy.fraction[y];
            for (int x = 0; x < narrow.width; x++) {
                int left = sx.first[x] * 3;
                int right = sx.second[x] * 3;
                float fx = sx.fraction[x];
                for (int c = 0; c < 3; c++, out++) {
                    halo[out] += bilinear(reduced, top, bottom, left + c, right + c, fx, fy);
                }
            }
        }
    }

    private static void blur(float[] input, float[] output, float[] horizontal, Size size,
                             int width, int height, double sigma, float blend) {
        float[] xKernel = kernel(gridSigma(sigma, width / (double) size.width));
        float[] yKernel = kernel(gridSigma(sigma, height / (double) size.height));
        int xRadius = xKernel.length / 2;
        int stride = size.width * 3;
        int[] sourceOffset = new int[size.width + 2 * xRadius];
        for (int x = 0; x < sourceOffset.length; x++) {
            sourceOffset[x] = reflected(x - xRadius, size.width) * 3;
        }
        float[] row = new float[sourceOffset.length * 3];
        for (int y = 0; y < size.height; y++) {
            int base = y * stride;
            for (int x = 0; x < sourceOffset.length; x++) {
                int in = base + sourceOffset[x];
                row[3 * x] = input[in];
                row[3 * x + 1] = input[in + 1];
                row[3 * x + 2] = input[in + 2];
            }
            for (int x = 0; x < stride; x += 3) {
                float red = 0f;
                float green = 0f;
                float blue = 0f;
                for (int k = 0, index = x; k < xKernel.length; k++, index += 3) {
                    float weight = xKernel[k];
                    red += row[index] * weight;
                    green += row[index + 1] * weight;
                    blue += row[index + 2] * weight;
                }
                horizontal[base + x] = red;
                horizontal[base + x + 1] = green;
                horizontal[base + x + 2] = blue;
            }
        }
        // The horizontal pass no longer needs input, so a reduced plane can also be the output.
        Arrays.fill(output, 0, size.elements(), 0f);
        int yRadius = yKernel.length / 2;
        for (int y = 0; y < size.height; y++) {
            int to = y * stride;
            for (int k = 0; k < yKernel.length; k++) {
                int from = reflected(y + k - yRadius, size.height) * stride;
                float weight = yKernel[k] * blend;
                for (int i = 0; i < stride; i++) {
                    output[to + i] += horizontal[from + i] * weight;
                }
            }
        }
    }

    private static double gridSigma(double sigma, double step) {
        // Area sampling and bilinear reconstruction already spread a point. Subtract
        // their approximate box + tent variance, in working-grid pixel units.
        double spread = sigma / step;
        double sampling = .25 * (1 - 1 / (step * step));
        return Math.sqrt(Math.max(0, spread * spread - sampling));
    }

    private static float[] kernel(double sigma) {
        int radius = (int) Math.floor(4 * sigma + .5);
        float[] weights = new float[2 * radius + 1];
        if (radius == 0) {
            weights[0] = 1;
            return weights;
        }
        double total = 0;
        for (int i = -radius; i <= radius; i++) {
            double weight = Math.exp(-.5 * (i / sigma) * (i / sigma));
            weights[i + radius] = (float) weight;
            total += weight;
        }
        for (int i = 0; i < weights.length; i++) {
            weights[i] = (float) (weights[i] / total);
        }
        return weights;
    }

    private static int reflected(int position, int size) {
        int mirror = Math.floorMod(position, 2 * size);
        return mirror < size ? mirror : 2 * size - mirror - 1;
    }

    private static void compositeRows(int[] argb, Rows rows, int width, int height, float[] halo, Size size,
                                      float amount) {
        SampleAxis sx = new SampleAxis(width, size.width);
        SampleAxis sy = new SampleAxis(height, size.height);
        float[] top = new float[3 * width];
        float[] bottom = new float[3 * width];
        int cachedTop = -1;
        int cachedBottom = -1;
        for (int y = 0; y < height; y++) {
            int first = sy.first[y];
            int second = sy.second[y];
            // Adjacent full-resolution rows repeatedly reference the same halo rows.
            if (cachedBottom == first && cachedTop != first) {
                float[] swap = top;
                top = bottom;
                bottom = swap;
                cachedBottom = cachedTop;
                cachedTop = first;
            }
            if (cachedTop != first) {
                sampleRow(halo, first * size.width * 3, sx, top);
                cachedTop = first;
            }
            if (cachedBottom != second) {
                sampleRow(halo, second * size.width * 3, sx, bottom);
                cachedBottom = second;
            }
            float fy = sy.fraction[y];
            int index = y * width;
            if (rows != null) {
                rows.read(y, argb);
                index = 0;
            }
            for (int x = 0, channel = 0; x < width; x++, index++, channel += 3) {
                int pixel = argb[index];
                float red = LINEAR[(pixel >>> 16) & 255];
                float green = LINEAR[(pixel >>> 8) & 255];
                float blue = LINEAR[pixel & 255];
                float keep = 1f - gain(red, green, blue, amount);
                int r = encode(red * keep + mix(top[channel], bottom[channel], fy));
                int g = encode(green * keep + mix(top[channel + 1], bottom[channel + 1], fy));
                int b = encode(blue * keep + mix(top[channel + 2], bottom[channel + 2], fy));
                argb[index] = (pixel & 0xff000000) | (r << 16) | (g << 8) | b;
            }
            if (rows != null) rows.write(y, argb);
        }
    }

    private static void sampleRow(float[] source, int offset, SampleAxis samples, float[] output) {
        for (int x = 0, channel = 0; x < samples.first.length; x++, channel += 3) {
            int left = offset + 3 * samples.first[x];
            int right = offset + 3 * samples.second[x];
            float fraction = samples.fraction[x];
            output[channel] = mix(source[left], source[right], fraction);
            output[channel + 1] = mix(source[left + 1], source[right + 1], fraction);
            output[channel + 2] = mix(source[left + 2], source[right + 2], fraction);
        }
    }

    private static float mix(float first, float second, float fraction) {
        return first + fraction * (second - first);
    }

    private static void composite(int[] argb, int width, int height, float[] halo, Size size, float amount) {
        compositeRows(argb, null, width, height, halo, size, amount);
    }

    private static float bilinear(float[] pixels, int top, int bottom, int left, int right, float x, float y) {
        float first = pixels[top + left] + x * (pixels[top + right] - pixels[top + left]);
        float second = pixels[bottom + left] + x * (pixels[bottom + right] - pixels[bottom + left]);
        return first + y * (second - first);
    }

    private static final class AreaAxis {
        final int[] first;
        final float[] weight;
        final float coverage;

        AreaAxis(int source, int target) {
            first = new int[source];
            weight = new float[source];
            coverage = target / (float) source;
            for (int i = 0; i < source; i++) {
                int start = i * target;
                first[i] = start / source;
                int available = source - (start % source);
                weight[i] = Math.min(target, available) / (float) source;
            }
        }
    }

    private static final class SampleAxis {
        final int[] first;
        final int[] second;
        final float[] fraction;

        SampleAxis(int output, int source) {
            first = new int[output];
            second = new int[output];
            fraction = new float[output];
            for (int i = 0; i < output; i++) {
                double center = (i + .5) * source / output - .5;
                int lo = (int) Math.floor(center);
                first[i] = Math.max(lo, 0);
                second[i] = Math.min(lo + 1, source - 1);
                fraction[i] = (float) (center - lo);
            }
        }
    }

    private static final class Size {
        final int width;
        final int height;

        Size(int width, int height) {
            this.width = width;
            this.height = height;
        }

        int elements() {
            return width * height * 3;
        }

        static Size forSigma(int width, int height, double sigma) {
            // Keep about three samples per sigma and cap both odd and extreme aspect ratios.
            double bound = Math.sqrt(MAX_GRID_PIXELS / ((double) width * height));
            double factor = Math.min(1, Math.min(bound, 3 / sigma));
            return new Size(Math.max(1, (int) (width * factor)), Math.max(1, (int) (height * factor)));
        }
    }

    private enum Tuning {
        SOFT(.20f, .72),
        STANDARD(.30f, 1.00),
        RICH(.43f, 1.38);

        final float fraction;
        final double radius;

        Tuning(float fraction, double radius) {
            this.fraction = fraction;
            this.radius = radius;
        }

        static Tuning from(String name) {
            if ("soft".equals(name)) {
                return SOFT;
            }
            if ("standard".equals(name)) {
                return STANDARD;
            }
            if ("rich".equals(name)) {
                return RICH;
            }
            throw new IllegalArgumentException("Unknown HDF preset");
        }
    }
}
