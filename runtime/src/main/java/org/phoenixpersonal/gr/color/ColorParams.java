package org.phoenixpersonal.gr.color;

import java.util.Arrays;

/** Fixed-order PE03 recipe controls. All values are signed, dimensionless and neutral at zero. */
public final class ColorParams {
    public static final int SATURATION = 0;
    public static final int TONALITY = 1;
    public static final int EXPOSURE = 2;
    public static final int HIGHLIGHTS = 3;
    public static final int SHADOWS = 4;
    public static final int WHITES = 5;
    public static final int BLACKS = 6;
    public static final int TEMPERATURE = 7;
    public static final int TINT = 8;
    public static final int VIBRANCE = 9;

    // HSL triplets: hue, saturation (OKLCh chroma), lightness.
    public static final int HSL_START = 10;
    public static final int HSL_BANDS = 8;
    public static final int HSL_RED = 0;
    public static final int HSL_ORANGE = 1;
    public static final int HSL_YELLOW = 2;
    public static final int HSL_GREEN = 3;
    public static final int HSL_CYAN = 4;
    public static final int HSL_BLUE = 5;
    public static final int HSL_PURPLE = 6;
    public static final int HSL_MAGENTA = 7;
    public static final int HSL_HUE = 0;
    public static final int HSL_SATURATION = 1;
    public static final int HSL_LIGHTNESS = 2;

    // Grading triplets: warmth, tint, lightness.
    public static final int GRADING_START = 34;
    public static final int GRADING_BANDS = 3;
    public static final int GRADE_SHADOW = 0;
    public static final int GRADE_MIDTONE = 1;
    public static final int GRADE_HIGHLIGHT = 2;
    public static final int GRADE_WARMTH = 0;
    public static final int GRADE_TINT = 1;
    public static final int GRADE_LIGHTNESS = 2;

    // Each channel has inner nodes at 25%, 50% and 75%, displaced vertically by up to 0.24.
    public static final int CURVE_START = 43;
    public static final int CURVE_CHANNELS = 4;
    public static final int CURVE_LUMA = 0;
    public static final int CURVE_RED = 1;
    public static final int CURVE_GREEN = 2;
    public static final int CURVE_BLUE = 3;
    public static final int CURVE_LOW = 0;
    public static final int CURVE_MID = 1;
    public static final int CURVE_HIGH = 2;
    public static final int COUNT = 55;

    private static final ColorParams NEUTRAL = new ColorParams(new float[COUNT]);
    private final float[] values;

    private ColorParams(float[] owned) {
        values = owned;
    }

    public static ColorParams neutral() {
        return NEUTRAL;
    }

    /** Takes a defensive copy; clamps finite values and rejects non-finite values or bad lengths. */
    public static ColorParams fromValues(float[] values) {
        if (values == null || values.length != COUNT) {
            throw new IllegalArgumentException("Expected " + COUNT + " PE03 controls");
        }
        float[] normalized = new float[COUNT];
        for (int i = 0; i < COUNT; i++) {
            normalized[i] = clamp(values[i], -1f, 1f);
        }
        return new ColorParams(normalized);
    }

    public static int hsl(int band, int component) {
        return triplet(HSL_START, HSL_BANDS, band, component);
    }

    public static int grading(int band, int component) {
        return triplet(GRADING_START, GRADING_BANDS, band, component);
    }

    public static int curve(int channel, int node) {
        return triplet(CURVE_START, CURVE_CHANNELS, channel, node);
    }

    private static int triplet(int start, int count, int band, int component) {
        if (band < 0 || band >= count || component < 0 || component > 2) {
            throw new IndexOutOfBoundsException("Control group index");
        }
        return start + 3 * band + component;
    }

    public float get(int index) {
        return values[index];
    }

    public ColorParams with(int index, float value) {
        float normalized = clamp(value, -1f, 1f);
        if (values[index] == normalized) return this;
        float[] updated = copyValues();
        updated[index] = normalized;
        return new ColorParams(updated);
    }

    /** Maps unit touch coordinates from the top left, with up positive for tonality. */
    public ColorParams withPad(float x, float y) {
        float saturation = 2f * clamp(x, 0f, 1f) - 1f;
        float tonality = 1f - 2f * clamp(y, 0f, 1f);
        if (values[SATURATION] == saturation && values[TONALITY] == tonality) return this;
        float[] updated = copyValues();
        updated[SATURATION] = saturation;
        updated[TONALITY] = tonality;
        return new ColorParams(updated);
    }

    public float padX() {
        return (values[SATURATION] + 1f) * .5f;
    }

    public float padY() {
        return (1f - values[TONALITY]) * .5f;
    }

    public ColorParams resetPad() {
        return withPad(.5f, .5f);
    }

    public float[] copyValues() {
        return values.clone();
    }

    public boolean isNeutral() {
        for (float value : values) {
            if (value != 0f) return false;
        }
        return true;
    }

    @Override public boolean equals(Object other) {
        return other instanceof ColorParams && Arrays.equals(values, ((ColorParams) other).values);
    }

    @Override public int hashCode() {
        return Arrays.hashCode(values);
    }

    private static float clamp(float value, float minimum, float maximum) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            throw new IllegalArgumentException("Color control must be finite");
        }
        if (value == 0f) return 0f;
        return Math.max(minimum, Math.min(maximum, value));
    }
}
