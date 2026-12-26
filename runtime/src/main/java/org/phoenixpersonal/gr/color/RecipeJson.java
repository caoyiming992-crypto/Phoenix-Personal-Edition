package org.phoenixpersonal.gr.color;

import org.phoenixpersonal.gr.core.ProfileJson;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;

/** Versioned single-recipe transfer format and shared field helpers for the local catalog. */
public final class RecipeJson {
    public static final int MAX_RECIPE_LENGTH = 16384;

    private RecipeJson() {}

    public static String encode(ColorRecipe recipe) {
        StringBuilder json = new StringBuilder(700).append("{\"schema\":").append(recipe.schemaVersion)
            .append(",\"id\":").append(quote(recipe.id)).append(",\"name\":").append(quote(recipe.name))
            .append(",\"base_lut_id\":").append(quote(recipe.baseLutId))
            .append(",\"base_lut_sha256\":").append(quote(recipe.baseLutSha256))
            .append(",\"strength_percent\":").append(recipe.strengthPercent)
            .append(recipe.copyQualityPreference < 0 ? "" : ",\"copy_quality\":" + recipe.copyQualityPreference)
            .append(",\"lens_profile_id\":").append(quote(recipe.lensProfileId)).append(",\"params\":[");
        float[] params = recipe.params.copyValues();
        for (int i = 0; i < params.length; i++) {
            if (i != 0) json.append(',');
            json.append(params[i]);
        }
        return json.append("],\"space_effects\":{\"hdf_enabled\":").append(recipe.spaceEffects.hdfEnabled)
            .append(",\"hdf_percent\":").append(recipe.spaceEffects.hdfStrengthPercent)
            .append(",\"hdf_preset\":").append(quote(recipe.spaceEffects.hdfPreset)).append("}}").toString();
    }

    public static ColorRecipe decode(String json) {
        return decode(ProfileJson.read(json, MAX_RECIPE_LENGTH));
    }

    /** Give an edited or unsaved draft a repeatable export ID without writing to the catalog. */
    public static ColorRecipe portable(ColorRecipe draft, ColorRecipe saved) {
        if (draft.equals(saved)) return draft;
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(encode(draft).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Required SHA-256 is unavailable", e);
        }
        StringBuilder id = new StringBuilder("draft-");
        for (byte item : digest) {
            id.append(Character.forDigit((item & 0xf0) >>> 4, 16));
            id.append(Character.forDigit(item & 0x0f, 16));
        }
        return draft.withIdentity(id.toString(), draft.name);
    }

    static ColorRecipe decode(Map<String, Object> root) {
        int schema = field(root, "schema", Integer.class);
        if (schema != ColorRecipe.SCHEMA_VERSION) throw new IllegalArgumentException("Unsupported color recipe schema " + schema);
        List<?> saved = field(root, "params", List.class);
        if (saved.size() != ColorParams.COUNT) throw new IllegalArgumentException("Invalid parameter count for color recipe schema 1");
        float[] params = new float[ColorParams.COUNT];
        for (int i = 0; i < params.length; i++) {
            Object entry = saved.get(i);
            if (!(entry instanceof Number)) throw new IllegalArgumentException("Invalid color parameter at index " + i);
            double value = ((Number) entry).doubleValue();
            if (!(value >= -1 && value <= 1)) throw new IllegalArgumentException("Out-of-range color parameter at index " + i);
            params[i] = (float) value;
        }
        Map<String, Object> spatial = object(root, "space_effects");
        return new ColorRecipe(field(root, "id", String.class), field(root, "name", String.class),
            nullable(root, "base_lut_id", String.class), nullable(root, "base_lut_sha256", String.class),
            field(root, "strength_percent", Integer.class), ColorParams.fromValues(params),
            nullable(root, "lens_profile_id", String.class), new ColorRecipe.SpaceEffects(field(spatial, "hdf_enabled", Boolean.class),
                field(spatial, "hdf_percent", Integer.class), field(spatial, "hdf_preset", String.class)))
                .withCopyQuality(root.containsKey("copy_quality") ? field(root, "copy_quality", Integer.class) : -1);
    }

    static String quote(String value) {
        if (value == null) return "null";
        // The callers validate recipe names, reference IDs, and fixed tokens at their input boundaries.
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    static <T> T nullable(Map<String, Object> root, String key, Class<T> type) {
        return root.containsKey(key) && root.get(key) == null ? null : field(root, key, type);
    }

    static <T> T field(Map<String, Object> root, String key, Class<T> type) {
        Object value = root.get(key);
        if (!type.isInstance(value)) throw new IllegalArgumentException("Missing or invalid color recipe field: " + key);
        return type.cast(value);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Map<String, Object> root, String key) {
        return field(root, key, Map.class);
    }
}
