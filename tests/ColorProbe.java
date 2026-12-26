import java.util.Arrays;
import org.phoenixpersonal.gr.color.ColorParams;
import org.phoenixpersonal.gr.color.LutCompiler;

import static org.phoenixpersonal.gr.color.ColorParams.*;

public final class ColorProbe {
    public static void main(String[] args) {
        parameterContract();
        atlasContract();
        toneAndGray();
        selectiveHue();
        gradingContract();
        curves();
        allControlsAffectOutput();
        System.out.println("PASS 7 color contracts");
    }

    private static void parameterContract() {
        ColorParams p = ColorParams.neutral();
        require(p.isNeutral() && p.padX() == .5f && p.padY() == .5f, "neutral center");
        ColorParams corner = p.with(VIBRANCE, .37f).withPad(-.1f, 1.1f);
        require(corner.get(SATURATION) == -1 && corner.get(TONALITY) == -1, "lower-left boundary");
        ColorParams topRight = p.withPad(1, 0);
        require(topRight.get(SATURATION) == 1 && topRight.get(TONALITY) == 1, "upper-right boundary");
        for (int i = 0; i <= 1000; i++) {
            float x = i / 1000f;
            float y = 1 - x;
            ColorParams pad = p.withPad(x, y);
            close(x, pad.padX(), 1e-7, "continuous 2D input x");
            close(y, pad.padY(), 1e-7, "continuous 2D input y");
            require(pad.equals(p.with(SATURATION, 2 * x - 1).with(TONALITY, 1 - 2 * y)), "shared advance controls");
        }
        require(corner.resetPad().get(VIBRANCE) == .37f, "pad-only reset");
        require(!corner.resetPad().isNeutral() && p.withPad(.5f, .5f).isNeutral(), "reset isolation");
        float[] values = corner.copyValues();
        ColorParams from = ColorParams.fromValues(values);
        values[VIBRANCE] = 0;
        require(corner.get(VIBRANCE) == .37f && from.get(VIBRANCE) == .37f, "snapshot owns parameter array");
        require(from.equals(corner) && from.hashCode() == corner.hashCode(), "persistence round trip");
        require(p.with(EXPOSURE, -0f).equals(p) && p.with(EXPOSURE, -2f).get(EXPOSURE) == -1, "canonical values");
        rejected(() -> p.withPad(Float.POSITIVE_INFINITY, 0));
        rejected(() -> p.with(EXPOSURE, Float.NaN));
        rejected(() -> ColorParams.fromValues(new float[54]));
        require(curve(CURVE_BLUE, CURVE_HIGH) == COUNT - 1, "last index");
        System.out.println("PASS pad mapping, inverse, advance sync, reset, invalid values, snapshot");
    }

    private static void atlasContract() {
        ColorParams p = ColorParams.neutral();
        int[] atlas = LutCompiler.bake64(p, null);
        require(atlas.length == 512 * 512, "native atlas size");
        require(atlas[0] == 0xff000000 && atlas[atlas.length - 1] == 0xffffffff, "atlas endpoints");
        require(atlas[63] == 0xffff0000 && atlas[64] == 0xff000004 && atlas[63 * 512] == 0xff00ff00
                && atlas[64 * 512] == 0xff000020, "atlas axis and blue tile direction");
        int[] clone = LutCompiler.bake64(p, atlas);
        require(atlas != clone && Arrays.equals(atlas, clone), "neutral preserves original asset");
        require(LutCompiler.mix(0xaa7f2040, 0xffb048e0, 0) == 0xaa7f2040, "zero effect");
        require(LutCompiler.mix(0xaa7f2040, 0xffb048e0, 50) == 0xaa983490, "half effect");
        require(LutCompiler.mix(0xaa7f2040, 0xffb048e0, 100) == 0xaab048e0, "full effect");
        require(!Arrays.equals(atlas, LutCompiler.bake64(p.withPad(.8f, .25f), null)), "pad transforms display RGB");
        double[] rgb = new double[3];
        LutCompiler.Reference ref = new LutCompiler.Reference(p, atlas);
        atlas[0] = 0xffffffff;
        ref.apply(0, 0, 0, rgb);
        require(rgb[0] == 0 && rgb[1] == 0 && rgb[2] == 0, "reference owns base input");
        rejected(() -> LutCompiler.bake64(p, new int[5]));
        rejected(() -> ref.apply(Double.NaN, .5, .5, rgb));
        rejected(() -> LutCompiler.mix(0, 0, -1));
        System.out.println("PASS 64 atlas axes, exact neutral asset, private reference base, strength endpoints");
    }

    private static void toneAndGray() {
        ColorParams neutral = ColorParams.neutral();
        double shadow = .18;
        double bright = .87;
        LutCompiler.Reference contrast = new LutCompiler.Reference(neutral.with(TONALITY, 1), null);
        require(eval(contrast, shadow)[0] < shadow && eval(contrast, bright)[0] > bright, "contrast direction");
        for (int sign : new int[]{1, -1}) {
            ColorParams adjusted = neutral.withPad(sign == 1 ? 1 : 0, sign == 1 ? 0 : 1)
                    .with(EXPOSURE, sign).with(SHADOWS, -sign).with(HIGHLIGHTS, sign)
                    .with(BLACKS, -sign).with(WHITES, sign).with(VIBRANCE, sign)
                    .with(hsl(HSL_RED, HSL_HUE), sign).with(hsl(HSL_BLUE, HSL_LIGHTNESS), -sign);
            LutCompiler.Reference ref = new LutCompiler.Reference(adjusted, null);
            double previous = -1;
            double maxGraySpread = 0;
            double maxGrayStep = 0;
            double[] rgb = new double[3];
            for (int i = 0; i <= 4096; i++) {
                double gray = i / 4096.0;
                ref.apply(gray, gray, gray, rgb);
                bounded(rgb);
                double spread = Math.max(Math.abs(rgb[0] - rgb[1]), Math.abs(rgb[0] - rgb[2]));
                maxGraySpread = Math.max(maxGraySpread, spread);
                require(rgb[0] + 1e-7 >= previous, "gray ramp reversal at " + i);
                if (i > 0) maxGrayStep = Math.max(maxGrayStep, rgb[0] - previous);
                previous = rgb[0];
            }
            require(maxGraySpread < 1e-6 && maxGrayStep < .005, "gray axis and transition continuity");
            close(0, eval(ref, 0)[0], 1e-7, "black endpoint");
            close(1, eval(ref, 1)[0], 1e-7, "white endpoint");
            System.out.printf(java.util.Locale.ROOT, "PASS gray ramp %d max RGB spread %.9f max step %.9f%n",
                    sign, maxGraySpread, maxGrayStep);
        }
    }

    private static void selectiveHue() {
        ColorParams p = ColorParams.neutral().with(hsl(HSL_RED, HSL_HUE), 1)
                .with(hsl(HSL_MAGENTA, HSL_HUE), -1).with(hsl(HSL_MAGENTA, HSL_SATURATION), .5f);
        LutCompiler.Reference ref = new LutCompiler.Reference(p, null);
        double[] previous = null;
        double maxStep = 0;
        double maxSeam = 0;
        for (int i = 0; i <= 1440; i++) {
            double[] rgb = oklch(.64, .09, i * .25);
            ref.apply(rgb[0], rgb[1], rgb[2], rgb);
            bounded(rgb);
            if (previous != null) {
                double diff = distance(previous, rgb);
                if (i == 1440 || i == 116) maxSeam = Math.max(maxSeam, diff);
                maxStep = Math.max(maxStep, diff);
            }
            previous = rgb;
        }
        require(maxSeam < .01 && maxStep < .01, "hue interval and 0/360 seam");
        double[] blue = oklch(.65, .10, 255);
        double[] output = new double[3];
        ref.apply(blue[0], blue[1], blue[2], output);
        require(distance(blue, output) < 1e-6, "red and magenta adjustment is selective");
        double[] red = oklch(.65, .10, 29);
        ref.apply(red[0], red[1], red[2], output);
        require(distance(red, output) > .04, "red hue is visibly altered");
        System.out.printf(java.util.Locale.ROOT, "PASS 8-band wrap, max adjacent RGB %.6f, seam %.6f%n", maxStep, maxSeam);
    }

    private static void gradingContract() {
        ColorParams p = ColorParams.neutral().with(grading(GRADE_SHADOW, GRADE_WARMTH), 1)
                .with(grading(GRADE_HIGHLIGHT, GRADE_WARMTH), -1);
        LutCompiler.Reference ref = new LutCompiler.Reference(p, null);
        double[] dark = eval(ref, .11);
        double[] light = eval(ref, .83);
        require(dark[0] > dark[2] && light[0] < light[2], "independent grading region signs");
        double maxStep = 0;
        double[] previous = eval(ref, 0);
        for (int i = 1; i <= 4096; i++) {
            double[] rgb = eval(ref, i / 4096.0);
            bounded(rgb);
            maxStep = Math.max(maxStep, distance(previous, rgb));
            previous = rgb;
        }
        require(maxStep < .012, "three region grading continuity");
        System.out.printf(java.util.Locale.ROOT, "PASS grading region separation, max adjacent RGB %.6f%n", maxStep);
    }

    private static void curves() {
        ColorParams p = ColorParams.neutral().with(curve(CURVE_RED, CURVE_LOW), 1)
                .with(curve(CURVE_RED, CURVE_MID), -1);
        LutCompiler.Reference ref = new LutCompiler.Reference(p, null);
        close(.49, eval(ref, .25)[0], 1e-8, "RGB curve node low");
        close(.49, LutCompiler.curve(p, CURVE_RED).applyAsDouble(.25), 1e-8, "UI evaluator uses production curve");
        close(.26, eval(ref, .50)[0], 1e-8, "RGB curve node mid and intentional reversal");
        close(.50, eval(ref, .50)[1], 1e-8, "RGB curve channel independence");
        LutCompiler.Reference monotonic = new LutCompiler.Reference(
                ColorParams.neutral().with(curve(CURVE_LUMA, CURVE_LOW), -.55f)
                        .with(curve(CURVE_LUMA, CURVE_MID), .25f)
                        .with(curve(CURVE_LUMA, CURVE_HIGH), .68f), null);
        double previous = 0;
        double maxStep = 0;
        for (int i = 0; i <= 4096; i++) {
            double v = i / 4096.0;
            double[] rgb = eval(monotonic, v);
            bounded(rgb);
            require(rgb[0] + 1e-7 >= previous, "monotone luminance nodes must stay monotone");
            maxStep = Math.max(maxStep, rgb[0] - previous);
            previous = rgb[0];
        }
        require(maxStep < .005, "continuous luminance curve");
        close(0, eval(ref, 0)[0], 1e-8, "pinned curve black");
        close(1, eval(ref, 1)[0], 1e-8, "pinned curve white");
        System.out.printf(java.util.Locale.ROOT, "PASS PCHIP curves, local reversal and endpoints, max luma step %.6f%n", maxStep);
    }

    private static void allControlsAffectOutput() {
        double[] output = new double[3];
        for (int control = 0; control < COUNT; control++) {
            LutCompiler.Reference ref = new LutCompiler.Reference(ColorParams.neutral().with(control, 1), null);
            boolean changed = false;
            for (int r = 0; r <= 8 && !changed; r++) {
                for (int g = 0; g <= 8 && !changed; g++) {
                    for (int b = 0; b <= 8 && !changed; b++) {
                        double[] src = {r / 8.0, g / 8.0, b / 8.0};
                        ref.apply(src[0], src[1], src[2], output);
                        bounded(output);
                        changed = distance(src, output) > .003;
                    }
                }
            }
            require(changed, "parameter " + control + " lacks color effect");
        }
        System.out.println("PASS all 55 controls affect output");
    }

    private static double[] eval(LutCompiler.Reference ref, double gray) {
        double[] rgb = new double[3];
        ref.apply(gray, gray, gray, rgb);
        return rgb;
    }

    private static void bounded(double[] rgb) {
        for (double v : rgb) require(v >= 0 && v <= 1 && Double.isFinite(v), "bounded finite color");
    }

    private static double distance(double[] a, double[] b) {
        return Math.max(Math.abs(a[0] - b[0]), Math.max(Math.abs(a[1] - b[1]), Math.abs(a[2] - b[2])));
    }

    private static double[] oklch(double l, double c, double hue) {
        double a = c * Math.cos(Math.toRadians(hue));
        double b = c * Math.sin(Math.toRadians(hue));
        double lp = Math.pow(l + .3963377774 * a + .2158037573 * b, 3);
        double mp = Math.pow(l - .1055613458 * a - .0638541728 * b, 3);
        double sp = Math.pow(l - .0894841775 * a - 1.2914855480 * b, 3);
        return new double[]{encode(4.0767416621 * lp - 3.3077115913 * mp + .2309699292 * sp),
                encode(-1.2684380046 * lp + 2.6097574011 * mp - .3413193965 * sp),
                encode(-.0041960863 * lp - .7034186147 * mp + 1.7076147010 * sp)};
    }

    private static double encode(double x) {
        return x <= .0031308 ? x * 12.92 : 1.055 * Math.pow(x, 1 / 2.4) - .055;
    }

    private static void rejected(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Bad boundary input accepted");
        } catch (IllegalArgumentException expected) {
            // The public boundary rejects malformed input.
        }
    }

    private static void close(double expected, double actual, double tolerance, String message) {
        require(Math.abs(expected - actual) <= tolerance, message + " expected " + expected + ", got " + actual);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
