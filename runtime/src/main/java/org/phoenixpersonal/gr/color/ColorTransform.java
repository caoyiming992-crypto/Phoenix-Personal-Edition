package org.phoenixpersonal.gr.color;

import static org.phoenixpersonal.gr.color.ColorParams.*;

/** PE03 look increment in D65 Oklab, with a final display-encoded RGB curve. */
final class ColorTransform {
    // OKLCh hue centers measured in degrees. The last interval wraps back to red.
    private static final double[] HUE_CENTERS = {29, 62, 103, 142, 195, 255, 294, 337};
    private final double saturation;
    private final double tonality;
    private final double exposure;
    private final double highlights;
    private final double shadows;
    private final double whites;
    private final double blacks;
    private final double temperature;
    private final double tint;
    private final double vibrance;
    private final float[] selective;
    private final float[] grades;
    private final Curve luma;
    private final Curve red;
    private final Curve green;
    private final Curve blue;
    private final boolean rgbCurves;
    private final boolean padOnly;
    private final double padChromaScale;

    ColorTransform(ColorParams p) {
        saturation = p.get(SATURATION);
        tonality = p.get(TONALITY);
        exposure = p.get(EXPOSURE);
        highlights = p.get(HIGHLIGHTS);
        shadows = p.get(SHADOWS);
        whites = p.get(WHITES);
        blacks = p.get(BLACKS);
        temperature = p.get(TEMPERATURE);
        tint = p.get(TINT);
        vibrance = p.get(VIBRANCE);
        selective = group(p, HSL_START, HSL_BANDS * 3);
        grades = group(p, GRADING_START, GRADING_BANDS * 3);
        luma = Curve.of(p, CURVE_LUMA);
        red = Curve.of(p, CURVE_RED);
        green = Curve.of(p, CURVE_GREEN);
        blue = Curve.of(p, CURVE_BLUE);
        rgbCurves = red != null || green != null || blue != null;
        boolean plainPad = true;
        for (int i = EXPOSURE; i < COUNT; i++) {
            if (p.get(i) != 0) { plainPad = false; break; }
        }
        padOnly = plainPad;
        padChromaScale = 1 + saturation * (saturation < 0 ? .54 : .40);
    }

    private static float[] group(ColorParams p, int start, int count) {
        float[] values = new float[count];
        boolean active = false;
        for (int i = 0; i < count; i++) {
            values[i] = p.get(start + i);
            active |= values[i] != 0f;
        }
        return active ? values : null;
    }

    void transformLinear(double r, double g, double b, double[] rgb) {
        toLab(r, g, b, rgb, 0);
        if (!transformLab(rgb[0], rgb[1], rgb[2], rgb)) {
            rgb[0]=r; rgb[1]=g; rgb[2]=b;
        }
    }

    static void toLab(double r, double g, double b, double[] dest, int offset) {
        // Matrices from Björn Ottosson's Oklab specification, direct from linear sRGB.
        double l = Math.cbrt(.4122214708 * r + .5363325363 * g + .0514459929 * b);
        double m = Math.cbrt(.2119034982 * r + .6806995451 * g + .1073969566 * b);
        double s = Math.cbrt(.0883024619 * r + .2817188376 * g + .6299787005 * b);
        dest[offset] = .2104542553 * l + .7936177850 * m - .0040720468 * s;
        dest[offset + 1] = 1.9779984951 * l - 2.4285922050 * m + .4505937099 * s;
        dest[offset + 2] = .0259040371 * l + .7827717662 * m - .8086757660 * s;
    }

    /** False keeps the input RGB exactly, without a Lab round trip. */
    boolean transformLab(double originalL, double originalA, double originalB, double[] rgb) {
        if (padOnly) {
            double light = bound(originalL + .72 * tonality * originalL * (1 - originalL) * (2 * originalL - 1));
            return finish(originalL, originalA, originalB, light,
                    originalA * padChromaScale, originalB * padChromaScale, rgb);
        }
        return advanced(originalL, originalA, originalB, rgb);
    }

    private boolean advanced(double originalL, double originalA, double originalB, double[] rgb) {
        double light = tone(originalL);
        double a = originalA;
        double labB = originalB;
        if (saturation != 0 || vibrance != 0 || selective != null) {
            double chroma = Math.sqrt(a * a + labB * labB);
            double sat = saturation * (saturation < 0 ? .54 : .40);
            if (vibrance != 0) {
                // Let low-chroma colors gain more. Ease off near the gray axis and near saturated colors.
                sat += vibrance * .44 * smooth(.008, .055, chroma) * (1 - smooth(.08, .23, chroma));
            }
            double shift = 0;
            if (selective != null && chroma > .004) {
                double hue = Math.toDegrees(Math.atan2(labB, a));
                if (hue < HUE_CENTERS[0]) hue += 360;
                int left = HUE_CENTERS.length - 1;
                while (left > 0 && hue < HUE_CENTERS[left]) left--;
                int right = (left + 1) % HUE_CENTERS.length;
                double rightCenter = right == 0 ? HUE_CENTERS[0] + 360 : HUE_CENTERS[right];
                double blend = smooth(HUE_CENTERS[left], rightCenter, hue);
                double presence = smooth(.004, .045, chroma);
                shift = Math.toRadians(28) * presence * selective(left, right, HSL_HUE, blend);
                sat += .46 * presence * selective(left, right, HSL_SATURATION, blend);
                light += .38 * light * (1 - light) * presence
                        * selective(left, right, HSL_LIGHTNESS, blend);
            }
            if (shift != 0) {
                double cosine = Math.cos(shift);
                double sine = Math.sin(shift);
                a = originalA * cosine - originalB * sine;
                labB = originalA * sine + originalB * cosine;
            }
            double scale = Math.max(.05, 1 + sat);
            a *= scale;
            labB *= scale;
        }

        // White balance and grading can intentionally tint gray. Their endpoint mask protects black and white.
        double mask = 4 * light * (1 - light);
        a += mask * (.013 * temperature + .034 * tint);
        labB += mask * (.048 * temperature - .009 * tint);
        if (grades != null) {
            double sh = 1 - smooth(.19, .54, light);
            double hi = smooth(.46, .86, light);
            double mid = 1 - sh - hi;
            double warmth = grade(GRADE_WARMTH, sh, mid, hi);
            double tintShift = grade(GRADE_TINT, sh, mid, hi);
            a += mask * (.010 * warmth + .031 * tintShift);
            labB += mask * (.033 * warmth - .008 * tintShift);
            light += mask * .082 * grade(GRADE_LIGHTNESS, sh, mid, hi);
        }
        light = luma == null ? bound(light) : luma.apply(bound(light));
        return finish(originalL, originalA, originalB, light, a, labB, rgb);
    }

    private static boolean finish(double originalL, double originalA,
                               double originalB, double light, double a, double labB, double[] rgb) {
        double dl = light - originalL;
        double da = a - originalA;
        double db = labB - originalB;
        double changeSquared = dl * dl + da * da + db * db;
        if (changeSquared < 1e-18) return false;
        gamut(light, a, labB, changeSquared, rgb);
        return true;
    }

    boolean hasRgbCurves() {
        return rgbCurves;
    }

    void encode(double[] rgb) {
        rgb[0] = encodeChannel(rgb[0], red);
        rgb[1] = encodeChannel(rgb[1], green);
        rgb[2] = encodeChannel(rgb[2], blue);
    }

    private static double encodeChannel(double linear, Curve curve) {
        double encoded = toEncoded(linear);
        return curve == null ? encoded : curve.apply(encoded);
    }

    private double tone(double x) {
        x += .62 * exposure * x * (1 - x);
        x += .72 * tonality * x * (1 - x) * (2 * x - 1);
        if (shadows != 0) x += .37 * shadows * x * (1 - x) * (1 - smooth(.06, .59, x));
        if (highlights != 0) x += .39 * highlights * x * (1 - x) * smooth(.49, .95, x);
        if (blacks != 0) x += .35 * blacks * x * (1 - x) * (1 - smooth(0, .35, x));
        if (whites != 0) x += .35 * whites * x * (1 - x) * smooth(.65, 1, x);
        return x;
    }

    private double selective(int left, int right, int component, double blend) {
        double from = selective[3 * left + component];
        return from + (selective[3 * right + component] - from) * blend;
    }

    private double grade(int component, double sh, double mid, double hi) {
        return sh * grades[component] + mid * grades[3 + component] + hi * grades[6 + component];
    }

    private static void gamut(double light, double a, double b, double changeSquared, double[] rgb) {
        fromLab(light, a, b, rgb);
        // At fixed Oklab lightness, an Oklab ray may exit and reenter near blue.
        // A linear-RGB ray from the equal-lightness gray crosses the sRGB box exactly once.
        double gray = light * light * light;
        double minimum = Math.min(rgb[0], Math.min(rgb[1], rgb[2]));
        double maximum = Math.max(rgb[0], Math.max(rgb[1], rgb[2]));
        double darkLoad = (gray - minimum) / Math.max(1e-15, gray);
        double brightLoad = (maximum - gray) / Math.max(1e-15, 1 - gray);
        double load = Math.max(darkLoad, brightLoad);
        final double knee = .91;
        if (load <= knee) return;
        double hardScale = Math.min(1, 1 / load);
        double overflow = load - knee;
        double width = 1 - knee;
        double softScale = (knee + width * overflow / (width + overflow)) / load;
        // Preserve unchanged saturated colors and blend in the soft shoulder with the edit.
        double soft = smooth(.000001, .0016, changeSquared);
        double scale = hardScale + (softScale - hardScale) * soft;
        for (int c = 0; c < 3; c++) rgb[c] = gray + (rgb[c] - gray) * scale;
    }

    static java.util.function.DoubleUnaryOperator curveEvaluator(ColorParams params, int channel) {
        Curve curve = Curve.of(params, channel);
        return x -> {
            if (!(0 <= x && x <= 1)) throw new IllegalArgumentException("Expected a normalized curve input");
            return curve == null ? x : curve.apply(x);
        };
    }

    private static void fromLab(double light, double a, double b, double[] rgb) {
        double l = light + .3963377774 * a + .2158037573 * b;
        double m = light - .1055613458 * a - .0638541728 * b;
        double s = light - .0894841775 * a - 1.2914855480 * b;
        l = l * l * l;
        m = m * m * m;
        s = s * s * s;
        rgb[0] = 4.0767416621 * l - 3.3077115913 * m + .2309699292 * s;
        rgb[1] = -1.2684380046 * l + 2.6097574011 * m - .3413193965 * s;
        rgb[2] = -.0041960863 * l - .7034186147 * m + 1.7076147010 * s;
    }

    static double toLinear(double encoded) {
        return encoded <= .04045 ? encoded / 12.92 : Math.pow((encoded + .055) / 1.055, 2.4);
    }

    static double toEncoded(double linear) {
        double v = bound(linear);
        return v <= .0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1 / 2.4) - .055;
    }

    private static double bound(double x) {
        return Math.max(0, Math.min(1, x));
    }

    private static double smooth(double left, double right, double x) {
        double t = bound((x - left) / (right - left));
        return t * t * (3 - 2 * t);
    }

    /**
     * Shape-preserving piecewise cubic Hermite for fixed x positions.
     * Local reversals are retained when a user moves a node past its neighbor in y.
     */
    private static final class Curve {
        private final double[] y;
        private final double[] tangent;

        private Curve(double[] y) {
            this.y = y;
            double[] diff = new double[4];
            for (int i = 0; i < diff.length; i++) diff[i] = y[i + 1] - y[i];
            tangent = new double[y.length];
            tangent[0] = edgeTangent(diff[0], diff[1]);
            tangent[4] = edgeTangent(diff[3], diff[2]);
            for (int i = 1; i < 4; i++) {
                double left = diff[i - 1];
                double right = diff[i];
                if (left * right > 0) tangent[i] = 2 * left * right / (left + right);
            }
        }

        private static double edgeTangent(double near, double next) {
            double estimate = (3 * near - next) * .5;
            if (estimate * near <= 0) return 0;
            if (near * next < 0 && Math.abs(estimate) > 3 * Math.abs(near)) return 3 * near;
            return estimate;
        }

        static Curve of(ColorParams p, int channel) {
            int start = curve(channel, CURVE_LOW);
            double low = p.get(start);
            double mid = p.get(start + 1);
            double high = p.get(start + 2);
            if (low == 0 && mid == 0 && high == 0) return null;
            return new Curve(new double[]{0, .25 + .24 * low, .50 + .24 * mid, .75 + .24 * high, 1});
        }

        double apply(double x) {
            double scaled = x * 4;
            int i = Math.min((int) scaled, 3);
            double t = scaled - i;
            double t2 = t * t;
            double t3 = t2 * t;
            return bound((2 * t3 - 3 * t2 + 1) * y[i] + (t3 - 2 * t2 + t) * tangent[i]
                    + (-2 * t3 + 3 * t2) * y[i + 1] + (t3 - t2) * tangent[i + 1]);
        }
    }
}
