package org.phoenixpersonal.gr.color;

import java.util.Objects;
import java.util.regex.Pattern;

/** Immutable SDR photo look. The global color amount and the spatial effect settings are independent. */
public final class ColorRecipe {
    public static final int SCHEMA_VERSION = 1;
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9._-]{0,79}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    public final int schemaVersion = SCHEMA_VERSION;
    public final String id;
    public final String name;
    public final String baseLutId;
    /** SHA-256 of the native display-encoded sRGB PNG atlas bytes. */
    public final String baseLutSha256;
    public final int strengthPercent;
    public final ColorParams params;
    public final String lensProfileId;
    public final SpaceEffects spaceEffects;
    public final int copyQualityPreference; // -1 follows the camera settings.

    public ColorRecipe(String id, String name, String baseLutId, String baseLutSha256, int strengthPercent,
                       ColorParams params, String lensProfileId, SpaceEffects spaceEffects) {
        this.copyQualityPreference = -1;
        this.id = validId(id, "recipe");
        this.name = validName(name);
        this.baseLutId = baseLutId == null ? null : validId(baseLutId, "LUT");
        if (baseLutId == null ? baseLutSha256 != null : baseLutSha256 == null || !SHA256.matcher(baseLutSha256).matches()) {
            throw new IllegalArgumentException("LUT ID and SHA-256 must refer to the same asset, or both be absent");
        }
        this.baseLutSha256 = baseLutSha256;
        this.strengthPercent = percent(strengthPercent);
        this.params = Objects.requireNonNull(params, "params");
        this.lensProfileId = lensProfileId == null ? null : validId(lensProfileId, "lens profile");
        this.spaceEffects = Objects.requireNonNull(spaceEffects, "spaceEffects");
    }

    private ColorRecipe(ColorRecipe source, String id, String name, int strengthPercent, ColorParams params,
                        String lensProfileId, SpaceEffects spaceEffects, int quality) {
        this.copyQualityPreference = quality;
        this.id = id;
        this.name = name;
        this.baseLutId = source.baseLutId;
        this.baseLutSha256 = source.baseLutSha256;
        this.strengthPercent = strengthPercent;
        this.params = params;
        this.lensProfileId = lensProfileId;
        this.spaceEffects = spaceEffects;
    }

    public ColorRecipe withParams(ColorParams value) {
        Objects.requireNonNull(value, "params");
        return params.equals(value) ? this : new ColorRecipe(this, id, name, strengthPercent, value, lensProfileId, spaceEffects, copyQualityPreference);
    }

    public ColorRecipe withStrength(int value) {
        percent(value);
        return strengthPercent == value ? this : new ColorRecipe(this, id, name, value, params, lensProfileId, spaceEffects, copyQualityPreference);
    }

    public ColorRecipe withLensProfile(String value) {
        if (value != null) validId(value, "lens profile");
        return Objects.equals(lensProfileId, value) ? this : new ColorRecipe(this, id, name, strengthPercent, params, value, spaceEffects, copyQualityPreference);
    }

    public ColorRecipe withSpaceEffects(SpaceEffects value) {
        Objects.requireNonNull(value, "spaceEffects");
        return spaceEffects.equals(value) ? this : new ColorRecipe(this, id, name, strengthPercent, params, lensProfileId, value, copyQualityPreference);
    }

    public ColorRecipe withCopyQuality(int preference) {
        if (preference < -1 || preference > 2) throw new IllegalArgumentException("Unknown JPEG copy quality");
        return preference == copyQualityPreference ? this : new ColorRecipe(this, id, name,
                strengthPercent, params, lensProfileId, spaceEffects, preference);
    }

    public int copyQuality(int fallback) { return copyQualityPreference < 0 ? fallback : copyQualityPreference; }

    /** Reset the color parameters and amount to their base look defaults. */
    public ColorRecipe resetAdjustments() {
        ColorRecipe base = ColorRecipes.preset(baseLutId);
        return withParams(ColorParams.neutral()).withStrength(base != null ? base.strengthPercent : 100);
    }

    ColorRecipe withIdentity(String newId, String newName) {
        return new ColorRecipe(this, validId(newId, "recipe"), validName(newName), strengthPercent, params, lensProfileId, spaceEffects, copyQualityPreference);
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ColorRecipe)) return false;
        ColorRecipe that = (ColorRecipe) other;
        return copyQualityPreference == that.copyQualityPreference && strengthPercent == that.strengthPercent && id.equals(that.id) && name.equals(that.name)
            && Objects.equals(baseLutId, that.baseLutId) && Objects.equals(baseLutSha256, that.baseLutSha256)
            && params.equals(that.params) && Objects.equals(lensProfileId, that.lensProfileId) && spaceEffects.equals(that.spaceEffects);
    }

    @Override public int hashCode() {
        return Objects.hash(id, name, baseLutId, baseLutSha256, strengthPercent, params, lensProfileId, spaceEffects, copyQualityPreference);
    }

    private static String validId(String value, String field) {
        if (value == null || !ID.matcher(value).matches()) throw new IllegalArgumentException("Invalid " + field + " ID");
        return value;
    }

    private static String validName(String value) {
        if (value == null) throw new IllegalArgumentException("Recipe name is required");
        String name = value.trim();
        if (name.isEmpty() || name.length() > 128) throw new IllegalArgumentException("Recipe name must have 1–128 UTF-16 units");
        for (int index = 0; index < name.length();) {
            int codePoint = name.codePointAt(index);
            if (Character.isISOControl(codePoint) || (codePoint >= 0xd800 && codePoint <= 0xdfff)) {
                throw new IllegalArgumentException("Invalid character in recipe name");
            }
            index += Character.charCount(codePoint);
        }
        return name;
    }

    private static int percent(int value) {
        if (value < 0 || value > 100) throw new IllegalArgumentException("Strength must be between 0 and 100 percent");
        return value;
    }

    /** Legacy HDF selection. The native camera keeps its own soft-focus preference. */
    public static final class SpaceEffects {
        public static final SpaceEffects DEFAULT = new SpaceEffects(false, 40, "standard");

        public final boolean hdfEnabled;
        public final int hdfStrengthPercent;
        public final String hdfPreset;

        public SpaceEffects(boolean hdfEnabled, int hdfStrengthPercent, String hdfPreset) {
            this.hdfEnabled = hdfEnabled;
            this.hdfStrengthPercent = percent(hdfStrengthPercent);
            if (!"standard".equals(hdfPreset) && !"soft".equals(hdfPreset) && !"rich".equals(hdfPreset)) {
                throw new IllegalArgumentException("Unknown HDF preset");
            }
            this.hdfPreset = hdfPreset;
        }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof SpaceEffects)) return false;
            SpaceEffects that = (SpaceEffects) other;
            return hdfEnabled == that.hdfEnabled && hdfStrengthPercent == that.hdfStrengthPercent && hdfPreset.equals(that.hdfPreset);
        }

        @Override public int hashCode() {
            return Objects.hash(hdfEnabled, hdfStrengthPercent, hdfPreset);
        }
    }
}
