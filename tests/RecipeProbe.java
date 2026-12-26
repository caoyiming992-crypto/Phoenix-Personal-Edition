package org.phoenixpersonal.gr.color;

import org.phoenixpersonal.gr.core.Profile;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public final class RecipeProbe {
    private static final String GR4_NEG = "27d11b2f60476022f736ace63cbc26ed5769ce001a172659d501353334e90b47";

    public static void main(String[] args) throws Exception {
        Path directory = new File(args[0]).toPath();
        presets();
        operations(directory);
        transfer(directory);
        migration(directory);
        lenses(directory);
        atomicWrites(directory);
        System.out.println("PASS recipe probe (6 scenarios)");
    }

    private static void presets() {
        List<ColorRecipe> regular = ColorRecipes.presets(false);
        require(regular.size() == 4, "only four original GR presets in the default list");
        List<ColorRecipe> all = ColorRecipes.presets(true);
        require(all.size() == 6, "two optional cinema looks");
        String[] ids = {"gr3-pos", "gr3-neg", "gr4-pos", "gr4-neg", "gr4-cine-y", "gr4-cine-g"};
        int[] defaultStrength = {85, 90, 85, 90, 75, 75};
        for (int i = 0; i < ids.length; i++) {
            ColorRecipe recipe = all.get(i);
            require(ids[i].equals(recipe.id) && ids[i].equals(recipe.baseLutId), "stable seed IDs");
            require(recipe.params.isNeutral() && recipe.strengthPercent == defaultStrength[i], "seed defaults");
        }
        require(GR4_NEG.equals(ColorRecipes.preset("gr4-neg").baseLutSha256), "frozen atlas identity");
        require(ColorRecipes.original().baseLutId == null, "stock color base has no LUT");
        require(ColorRecipes.preset("not-a-seed") == null, "unknown seed cannot silently use the original look");
        System.out.println("PASS four defaults, two optional presets, frozen IDs, default strengths and PNG digest");
    }

    private static void operations(Path directory) throws Exception {
        File file = directory.resolve("operations.json").toFile();
        ColorRecipeStore store = ColorRecipeStore.open(file);
        ColorRecipe preset = ColorRecipes.preset("gr4-neg");
        ColorParams adjusted = ColorParams.neutral().withPad(.4375f, -.66f).with(ColorParams.TINT, .1234567f);
        ColorRecipe look = preset.withParams(adjusted).withStrength(63);
        ColorRecipe saved = store.saveCurrent("日落 \"猫\" \\ ☀ 🌇", look);
        ColorRecipe copy = store.copy(saved.id, saved.name);
        require(!saved.id.equals(copy.id), "same display names do not overwrite recipes");
        require(copy.params.equals(saved.params), "clone has the complete look");
        require(store.rename(preset.id, "factory") == null && store.get(preset.id).equals(preset), "preset cannot be renamed");
        require(!store.delete(preset.id), "preset cannot be deleted");
        require(store.favorite(preset.id, true), "preset can be favorited without editing it");
        require(store.favorite(saved.id, true), "personal favorite");
        store.rename(copy.id, "副本");
        store.saveWorkingLook(look);
        ColorRecipeStore reopened = ColorRecipeStore.open(file);
        require(saved.equals(reopened.get(saved.id)) && "副本".equals(reopened.get(copy.id).name), "same settings after reopen");
        require(reopened.isFavorite(preset.id) && reopened.isFavorite(saved.id), "favorites survive reopen");
        require(look.equals(reopened.workingLook()), "complete look survives reopen");
        require(adjusted.padX() == reopened.workingLook().params.padX()
                && adjusted.padY() == reopened.workingLook().params.padY()
                && reopened.workingLook().params.get(ColorParams.TINT) == .1234567f, "both UI representations reopen exactly");
        ColorRecipe reset = reopened.workingLook().resetAdjustments();
        require(reset.params.isNeutral() && reset.strengthPercent == 90 && GR4_NEG.equals(reset.baseLutSha256), "reset keeps selected GR and its default strength");
        require(reopened.delete(saved.id) && !reopened.delete(saved.id), "owned delete is explicit and retry-safe");
        reopened.saveWorkingLook(null);
        reopened = ColorRecipeStore.open(file);
        require(reopened.get(saved.id) == null && !reopened.isFavorite(saved.id) && reopened.workingLook() == null, "clear and delete persist");
        require(reopened.recipes(false).size() == 5 && reopened.get("gr4-neg").equals(preset), "no collateral delete");
        reopened.saveWorkingLook(reopened.get(copy.id).withStrength(29));
        reopened.rename(copy.id, "正在使用");
        reopened = ColorRecipeStore.open(file);
        require(reopened.workingLook().id.equals(copy.id) && "正在使用".equals(reopened.workingLook().name)
                && reopened.workingLook().strengthPercent == 29, "renaming the active owned recipe preserves its edited draft");
        reopened.delete(copy.id);
        reopened = ColorRecipeStore.open(file);
        require(reopened.workingLook() == null && reopened.get(copy.id) == null, "deleting the active owned recipe clears its draft");
        System.out.println("PASS save, clone, protected presets, duplicate names, rename, favorite, reset, delete, exact reopen and active draft lifecycle");
    }

    private static void transfer(Path directory) throws Exception {
        ColorRecipeStore from = ColorRecipeStore.open(directory.resolve("from.json").toFile());
        ColorRecipeStore to = ColorRecipeStore.open(directory.resolve("to.json").toFile());
        ColorRecipe recipe = from.saveCurrent("同名", ColorRecipes.preset("gr4-neg").withStrength(52));
        ColorRecipe incoming = to.saveCurrent("同名", ColorRecipes.original());
        String json = from.exportRecipe(recipe.id);
        require(to.importRecipe(json).status == ColorRecipeStore.ImportStatus.IMPORTED, "same name import succeeds");
        require(to.importRecipe(json).status == ColorRecipeStore.ImportStatus.ALREADY_PRESENT, "repeated import is idempotent");
        require(to.importRecipe(json.replace("\"同名\"", "\"异名\"")).status == ColorRecipeStore.ImportStatus.ID_CONFLICT, "same ID conflict is explicit");
        require(recipe.equals(to.get(recipe.id)) && incoming.equals(to.get(incoming.id)), "conflict leaves both originals alone");
        require(to.importRecipe(json, id -> null).status == ColorRecipeStore.ImportStatus.MISSING_ASSET, "missing LUT is explicit");
        require(to.importRecipe(json, id -> repeat("b", 64)).status == ColorRecipeStore.ImportStatus.ASSET_MISMATCH, "wrong LUT digest is explicit");
        String incompatible = json.replace("\"schema\":1", "\"schema\":99");
        expectIllegal(() -> to.importRecipe(incompatible));
        expectIllegal(() -> to.importRecipe(json.replace("\"schema\":1", "\"schema\":1,\"schema\":1")));
        expectIllegal(() -> to.importRecipe(json.replace("\"schema\":1", "\"schema\":1.0")));
        expectIllegal(() -> to.importRecipe(json.replaceFirst("0\\.0", "1e999")));
        expectIllegal(() -> to.importRecipe(json.replaceFirst("0\\.0", "1.5")));
        require(to.importRecipe(from.exportRecipe("gr4-neg")).status == ColorRecipeStore.ImportStatus.ALREADY_PRESENT, "preset import stays a preset");
        require(ColorRecipeStore.open(directory.resolve("to.json").toFile()).get(recipe.id).equals(recipe), "versioned import is durable");
        ColorRecipe preset = from.get("gr4-neg");
        ColorRecipe adjustedPreset = preset.withParams(ColorParams.neutral().withPad(.25f, -.5f));
        ColorRecipe adjustedPersonal = recipe.withStrength(33);
        require(RecipeJson.portable(recipe, from.get(recipe.id)).equals(recipe), "unchanged recipe retains its ID");
        for (ColorRecipe draft : Arrays.asList(adjustedPreset, adjustedPersonal)) {
            ColorRecipe portable = RecipeJson.portable(draft, from.get(draft.id));
            require(portable.id.startsWith("draft-") && !portable.id.equals(draft.id), "an edited draft has its own portable ID");
            require(portable.params.equals(draft.params) && portable.strengthPercent == draft.strengthPercent, "portable draft keeps look");
            String draftJson = RecipeJson.encode(portable);
            require(draftJson.equals(RecipeJson.encode(RecipeJson.portable(draft, from.get(draft.id)))), "draft export identity is deterministic");
            require(to.importRecipe(draftJson).status == ColorRecipeStore.ImportStatus.IMPORTED, "edited draft imports without ID collision");
            require(to.importRecipe(draftJson).status == ColorRecipeStore.ImportStatus.ALREADY_PRESENT, "edited draft reimport is idempotent");
            require(!draft.equals(to.get(draft.id)), "import of a draft keeps the prior recipe");
        }
        System.out.println("PASS JSON transfer, portable edited drafts, duplicate keys, unsupported schema, parameter bounds, asset conflicts and exact reimport");
    }

    private static void migration(Path directory) throws Exception {
        String old = "{\"schema\":1,\"mode\":\"gr\",\"photo\":{\"lut\":\"GR3 Neg\",\"lut_percent\":37,"
            + "\"hdf_enabled\":true,\"hdf_percent\":57,\"hdf_preset\":\"rich\"},"
            + "\"video\":{\"lut\":\"GR4 Cine Y\",\"lut_percent\":72}}";
        Profile legacy = Profile.parse(old);
        File file = directory.resolve("previous.json").toFile();
        ColorRecipeStore store = ColorRecipeStore.open(file);
        ColorRecipe migrated = store.migrateLegacy(legacy);
        require(migrated.params.isNeutral() && migrated.strengthPercent == 37 && "gr3-neg".equals(migrated.baseLutId), "migrate legacy color as-is");
        require(migrated.spaceEffects.hdfEnabled && migrated.spaceEffects.hdfStrengthPercent == 57
                && "rich".equals(migrated.spaceEffects.hdfPreset), "migrate independent HDF");
        require(migrated.spaceEffects.equals(migrated.withStrength(0).spaceEffects)
                && migrated.spaceEffects.equals(migrated.resetAdjustments().spaceEffects), "global strength and color reset do not affect HDF");
        store = ColorRecipeStore.open(file);
        require(store.legacyProfile().encode().equals(legacy.encode()), "legacy mode, optional group, HDF and video survive");
        require(store.workingLook().equals(migrated), "active old look reopens");
        store.saveWorkingLook(migrated.withStrength(41));
        store.migrateLegacy(Profile.defaults());
        require(store.workingLook().strengthPercent == 41 && store.legacyProfile().encode().equals(legacy.encode()), "retry preserves newer data");
        ColorRecipeStore stock = ColorRecipeStore.open(directory.resolve("stock.json").toFile());
        Profile stockLegacy = Profile.parse(old.replace("\"gr\"", "\"stock\""));
        stock.migrateLegacy(stockLegacy);
        require(stock.workingLook() == null && !stock.legacyProfile().gr, "legacy stock stays inactive");
        ColorRecipeStore cinema = ColorRecipeStore.open(directory.resolve("cinema.json").toFile());
        Profile disabledCinema = Profile.defaults().withPhoto(true, false, "gr4-cine-g", 75, true, 40, "soft");
        cinema.migrateLegacy(disabledCinema);
        require(cinema.workingLook() == null && "gr4-cine-g".equals(cinema.legacyProfile().lut), "preserve disabled cinema without applying it");
        System.out.println("PASS schema 1 migration, legacy stock/cinema bypass, exact retained video/HDF and retry safety");
    }

    private static void lenses(Path directory) throws Exception {
        ColorRecipe look = ColorRecipes.preset("gr4-neg").withParams(ColorParams.neutral().withPad(.25f, -.625f));
        List<String> ids = Arrays.asList("aurora-main", "aurora-ultrawide", "aurora-floating-tele", "aurora-periscope-tele");
        int[] vendorRoles = {0, 21, 20, 23};
        File file = directory.resolve("lenses.json").toFile();
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            LensProfile profile = LensProfile.fromId(id);
            require(id.equals(profile.id) && profile.physicalCameraId == null && profile.isNeutral(), "known hardware role, unknown physical ID");
            require(LensProfile.forVendorRole("aurora", vendorRoles[i]) == profile, "vendor role resolves only with verified device identity");
            ColorRecipe selected = look.withLensProfile(profile.id);
            ColorRecipeStore.open(file).saveWorkingLook(selected);
            ColorRecipe reloaded = ColorRecipeStore.open(file).workingLook();
            require(id.equals(reloaded.lensProfileId) && reloaded.params.equals(look.params)
                    && reloaded.baseLutSha256.equals(look.baseLutSha256) && reloaded.strengthPercent == 90, "lens choice does not alter base look");
        }
        require(LensProfile.forPhysicalId("0") == LensProfile.UNKNOWN && LensProfile.forPhysicalId("120mm") == LensProfile.UNKNOWN
                && LensProfile.forPhysicalId(null) == LensProfile.UNKNOWN, "no fabricated physical ID mapping");
        require(LensProfile.forVendorRole("madrid", 20) == LensProfile.UNKNOWN
                && LensProfile.forVendorRole("aurora", 4) == LensProfile.UNKNOWN
                && LensProfile.forVendorRole(null, 0) == LensProfile.UNKNOWN, "foreign device and unknown role stay neutral");
        require(LensProfile.fromId("tele") == LensProfile.UNKNOWN && LensProfile.UNKNOWN.isNeutral(), "unverified lens uses identity adjustment");
        require(look.withLensProfile(null).lensProfileId == null, "unknown active lens can clear the current binding");
        System.out.println("PASS four vendor-role keys and neutral looks, persistence, foreign-device fallback, unknown physical IDs and focal-length labels");
    }

    private static void atomicWrites(Path directory) throws Exception {
        Path file = directory.resolve("atomic.json");
        ColorRecipeStore left = ColorRecipeStore.open(file.toFile());
        ColorRecipeStore right = ColorRecipeStore.open(file.toFile());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread first = new Thread(() -> saveBatch(left, "A", failure));
        Thread second = new Thread(() -> saveBatch(right, "B", failure));
        first.start();
        second.start();
        first.join();
        second.join();
        require(failure.get() == null, "concurrent save: " + failure.get());
        require(ColorRecipeStore.open(file.toFile()).recipes(true).size() == 30, "no updates lost across open handles");
        byte[] malformed = "{\"schema\":1".getBytes(StandardCharsets.UTF_8);
        Files.write(file, malformed);
        expectIo(() -> left.saveCurrent("no overwrite", ColorRecipes.original()));
        expectIo(() -> ColorRecipeStore.open(file.toFile()));
        require(Arrays.equals(Files.readAllBytes(file), malformed), "invalid persistence preserved for recovery");
        Path readOnlyParent = directory.resolve("blocked");
        Files.write(readOnlyParent, Collections.singleton("ordinary file"), StandardCharsets.UTF_8);
        expectIo(() -> ColorRecipeStore.open(readOnlyParent.resolve("store.json").toFile()));
        System.out.println("PASS atomic reopen, concurrent handles with no lost updates, corrupt config and invalid storage path rejection");
    }

    private static void saveBatch(ColorRecipeStore store, String prefix, AtomicReference<Throwable> failure) {
        try {
            for (int i = 0; i < 12; i++) store.saveCurrent(prefix + i, ColorRecipes.original());
        } catch (Exception e) {
            failure.compareAndSet(null, e);
        }
    }

    private static String repeat(String token, int count) {
        return String.join("", Collections.nCopies(count, token));
    }

    private interface CheckedCall {
        void run() throws Exception;
    }

    private static void expectIllegal(CheckedCall call) throws Exception {
        try { call.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("expected malformed JSON rejection");
    }

    private static void expectIo(CheckedCall call) throws Exception {
        try { call.run(); } catch (java.io.IOException expected) { return; }
        throw new AssertionError("expected configuration I/O failure");
    }

    private static void require(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }
}
