package org.phoenixpersonal.gr.color;

import org.phoenixpersonal.gr.core.Profile;
import org.phoenixpersonal.gr.nativecapture.CaptureStyle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Frozen native presets and the mapping from PE02 settings to the versioned photo look. */
public final class ColorRecipes {
    private static final ColorRecipe ORIGINAL = new ColorRecipe("original", "Original", null, null, 100,
        ColorParams.neutral(), null, ColorRecipe.SpaceEffects.DEFAULT);
    private static final ColorRecipe NATURAL_SDR = new ColorRecipe("pe04-natural-sdr", "自然 · SDR 色调",
            null, null, 100, ColorParams.neutral().with(ColorParams.HIGHLIGHTS, -.12f)
            .with(ColorParams.SHADOWS, .08f), null, ColorRecipe.SpaceEffects.DEFAULT);
    private static final Map<String, ColorRecipe> PRESETS = new LinkedHashMap<>();
    private static final List<ColorRecipe> REGULAR;
    private static final List<ColorRecipe> ALL;
    private static final List<ColorRecipe> PALETTE;

    static {
        List<ColorRecipe> regular = new ArrayList<>();
        for (CaptureStyle style : CaptureStyle.values()) {
            ColorRecipe recipe = new ColorRecipe(style.id(), style.label(), style.id(), atlasSha256(style),
                style.defaultPercent(), ColorParams.neutral(), null, ColorRecipe.SpaceEffects.DEFAULT);
            PRESETS.put(recipe.id, recipe);
            if (!style.isCinema()) regular.add(recipe);
        }
        REGULAR = Collections.unmodifiableList(regular);
        ALL = Collections.unmodifiableList(new ArrayList<>(PRESETS.values()));
        tuned("gr3-pos-r3-v1", "GR3 Pos · 自然 R3", "219073fdee04d1a093b0de14ed04338c0985d99ce791aaa6eeec67d71d85e6d8");
        tuned("gr3-neg-r3-v1", "GR3 Neg · 自然 R3", "cbaa2837f30aaf0bb8d39fe4637663209d4c50acd066b33c6f6af774fbb4d21e");
        tuned("gr4-pos-r3-v1", "GR4 Pos · 自然 R3", "1a93df452d20b07b6129dd32057b005e7ad1020256225c5b49518c622e25f2eb");
        tuned("gr4-neg-r3-v1", "GR4 Neg · 自然 R3", "b92c3e9b7437fc43ba359f51152fb1f63dd176c41df23035f09d14b09d16f0b5");
        tuned("gr3-pos-reference-v1", "GR3 Pos · 样片校准", "04f7cc90272b4a81937a0795d7b9c332cfc5f9da269c6f5d312f5df089563ff2");
        tuned("gr3-neg-reference-v1", "GR3 Neg · 样片校准", "5ae794682c01b505b7e76b1405ca40f1231732a367d84429876cab38a7a6f52c");
        tuned("gr4-pos-reference-v1", "GR4 Pos · 样片校准", "49c3c9140f642cc682b7c075baa86a293b4c45890b73b4c11c37cd6f3116b10c");
        tuned("gr4-neg-reference-v1", "GR4 Neg · 样片校准", "86e4bded6033e2a0f4823dde92e4c349c0b3aabb5d0f8ce58af97b869d797b15");
        tuned("gr3-pos-reference-v2", "GR3 正片 · V2", "9643013cea7646ec03c5182c7cb9126e0b13c6d91ac3ff58993591e8cd7aca6f");
        tuned("gr3-neg-reference-v2", "GR3 负片 · V2", "17ac60586a232288c58908005e1c3601be2782648d5b783fd1f3abc7a0a5cdf3");
        tuned("gr4-pos-reference-v2", "GR4 正片 · V2", "feda9cbd4ae3d852210de2ebdf9bdc8beaec58a0224e6ec73e3a4c92a6770252");
        tuned("gr4-neg-reference-v2", "GR4 负片 · V2", "16e096e3fbbd304450267cb26604ae6476b8aa58e02b4545d32d9d3010eff3c1");
        PALETTE = Collections.unmodifiableList(new ArrayList<>(PRESETS.values()));
    }

    private static void tuned(String id, String name, String digest) {
        PRESETS.put(id, new ColorRecipe(id, name, id, digest, 100, ColorParams.neutral(),
                null, ColorRecipe.SpaceEffects.DEFAULT));
    }

    private ColorRecipes() {}

    @FunctionalInterface
    public interface AssetResolver {
        /** Return the verified native atlas digest, or null when the ID is unavailable. */
        String knownSha256(String lutId);
    }

    public static ColorRecipe original() { return ORIGINAL; }
    public static ColorRecipe naturalSdr() { return NATURAL_SDR; }
    public static ColorRecipe preset(String id) { return PRESETS.get(id); }

    public static List<ColorRecipe> presets(boolean includeCinema) {
        return includeCinema ? ALL : REGULAR;
    }

    /** Classic native identities are fixed. The additional looks belong only to the personal palette. */
    public static List<ColorRecipe> palettePresets() { return PALETTE; }

    public static String atlasPath(String id) {
        CaptureStyle classic = CaptureStyle.fromId(id);
        if (classic != null) return classic.assetPath();
        return PRESETS.containsKey(id) ? "phoenix/palette/r3/atlases/" + id + ".png" : null;
    }

    public static String presetAssetSha256(String lutId) {
        ColorRecipe recipe = preset(lutId);
        return recipe == null ? null : recipe.baseLutSha256;
    }

    public static ColorRecipe fromLegacy(Profile profile) {
        ColorRecipe base = profile.lut == null ? original() : preset(profile.lut);
        return base.withStrength(profile.lutPercent)
            .withSpaceEffects(new ColorRecipe.SpaceEffects(profile.hdf, profile.hdfPercent, profile.preset));
    }

    // The encoded asset digests come from evidence/pe02/core/assets.json, png_sha256.
    private static String atlasSha256(CaptureStyle style) {
        switch (style) {
            case GR3_POS: return "eb9e532576ae11eb1d58ce06d2bbbbfee5ab8390e9b2d2031c099096a272cf7a";
            case GR3_NEG: return "d6e65401ff087c693d573d2b2fa22812ddb33f107b2cba016c84d0346cdfaa12";
            case GR4_POS: return "340af0ecc5ccaa3ebb1618c21267fd83f18f604ead2bc4837d20cd7eb5f32bf2";
            case GR4_NEG: return "27d11b2f60476022f736ace63cbc26ed5769ce001a172659d501353334e90b47";
            case GR4_CINE_Y: return "ac6e089962ed8d22192dc5aecbe6f6719765a7001c028e364cbb3fd9cc85e87d";
            case GR4_CINE_G: return "24bd30abd71ffbc3b797d4ee8d400cd4a61a13dbe885f793e6f73b3e191c706a";
            default: throw new IllegalArgumentException("No frozen atlas for " + style.id());
        }
    }
}
