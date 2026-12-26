package org.phoenixpersonal.gr.capture;

import android.graphics.Bitmap;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.phoenixpersonal.gr.color.ColorParams;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.color.LutCompiler;

/** Exact, unmixed atlas shared by the preview worker and independently accepted stills. */
final class PaletteAtlas {
    private static final int CAPACITY = 3;
    private static final Map<Look, PaletteAtlas> CACHE = new LinkedHashMap<>(CAPACITY, .75f, true);
    // Confined to LatestBake's single preview worker. A still can compile its own recipe independently.
    private static String preparedDigest;
    private static LutCompiler.PreparedInput preparedInput;

    interface Base { int[] load() throws IOException; }

    private final int[] pixels;

    private PaletteAtlas(int[] pixels) {
        this.pixels = pixels;
    }

    static PaletteAtlas prepare(ColorRecipe recipe, Base base) throws IOException {
        return prepare(recipe, base, false, null);
    }

    static PaletteAtlas preparePreview(ColorRecipe recipe, Base base) throws IOException {
        return prepare(recipe, base, true, null);
    }

    static PaletteAtlas preparePreview(ColorRecipe recipe, Base base, java.util.concurrent.Executor helper) throws IOException {
        return prepare(recipe, base, true, helper);
    }

    // Accessed by the one palette-atlas worker, never by the JPEG worker.
    static boolean needsInput(String digest) {
        return preparedInput == null || !Objects.equals(preparedDigest, digest);
    }

    static void prepareInput(String digest, int[] source, java.util.concurrent.Executor helper) {
        if (preparedInput == null) preparedInput = new LutCompiler.PreparedInput(source,helper);
        else preparedInput.replaceBase(source,helper);
        preparedDigest = digest;
    }

    private static PaletteAtlas prepare(ColorRecipe recipe, Base base, boolean preview, java.util.concurrent.Executor helper) throws IOException {
        Look key = new Look(recipe);
        synchronized (CACHE) {
            PaletteAtlas cached = CACHE.get(key);
            if (cached != null) return cached;
        }

        // Either worker may finish a miss first. JPEG processing never waits on preview work.
        int[] pixels;
        if (preview && !recipe.params.isNeutral()) {
            if (needsInput(recipe.baseLutSha256))
                prepareInput(recipe.baseLutSha256, recipe.baseLutId == null ? null : base.load(),helper);
            pixels = preparedInput.bake(recipe.params, helper);
        } else {
            pixels = LutCompiler.bake64(recipe.params, recipe.baseLutId == null ? null : base.load());
        }
        PaletteAtlas baked = new PaletteAtlas(pixels);
        synchronized (CACHE) {
            PaletteAtlas cached = CACHE.get(key);
            if (cached != null) return cached;
            if (CACHE.size() == CAPACITY) CACHE.remove(CACHE.keySet().iterator().next());
            CACHE.put(key, baked);
            return baked;
        }
    }

    Bitmap bitmap() {
        return Bitmap.createBitmap(pixels, LutCompiler.SIZE, LutCompiler.SIZE, Bitmap.Config.ARGB_8888);
    }

    void sample(double r, double g, double b, double[] rgb) {
        LutCompiler.sample64(pixels, r, g, b, rgb);
    }

    int node(int index) { return pixels[index]; }

    LutCompiler.Rgb8Sampler rgb8Sampler() { return new LutCompiler.Rgb8Sampler(pixels); }

    private static final class Look {
        private final String base;
        private final String digest;
        private final ColorParams params;

        Look(ColorRecipe recipe) {
            base = recipe.baseLutId;
            digest = recipe.baseLutSha256;
            params = recipe.params;
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Look)) return false;
            Look look = (Look) other;
            return Objects.equals(base, look.base) && Objects.equals(digest, look.digest)
                    && params.equals(look.params);
        }

        @Override public int hashCode() {
            return Objects.hash(base, digest, params);
        }
    }
}
