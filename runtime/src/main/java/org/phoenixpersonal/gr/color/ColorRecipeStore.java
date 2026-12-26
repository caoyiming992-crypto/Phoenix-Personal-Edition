package org.phoenixpersonal.gr.color;

import org.phoenixpersonal.gr.core.Profile;
import org.phoenixpersonal.gr.core.ProfileJson;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** App-private photo catalog. Run open and mutations on an I/O thread. Read methods use the loaded snapshot. */
public final class ColorRecipeStore {
    private static final int STORE_SCHEMA = 1;
    private static final int MAX_OWNED = 128;
    private static final int MAX_STORE_LENGTH = 262144;
    private static final Object PROCESS_LOCK = new Object();

    public enum ImportStatus { IMPORTED, ALREADY_PRESENT, ID_CONFLICT, MISSING_ASSET, ASSET_MISMATCH }

    public static final class ImportResult {
        public final ImportStatus status;
        public final ColorRecipe recipe;

        private ImportResult(ImportStatus status, ColorRecipe recipe) {
            this.status = status;
            this.recipe = recipe;
        }
    }

    private final ColorRecipes.AssetResolver assets;
    private final Path file;
    private final Path lockFile;
    private volatile State snapshot;

    private ColorRecipeStore(Path file, ColorRecipes.AssetResolver assets) throws IOException {
        this.assets = assets;
        this.file = file;
        if (file.getFileName() == null || !Files.isDirectory(file.getParent())) {
            throw new IOException("Color recipe storage directory is unavailable");
        }
        this.lockFile = file.resolveSibling(file.getFileName() + ".lock");
        this.snapshot = read(file);
    }

    public static ColorRecipeStore open(File stateFile) throws IOException {
        return open(stateFile, ColorRecipes::presetAssetSha256);
    }

    public static ColorRecipeStore open(File stateFile, ColorRecipes.AssetResolver assets) throws IOException {
        return new ColorRecipeStore(stateFile.getCanonicalFile().toPath(), assets);
    }

    public List<ColorRecipe> recipes(boolean includeCinema) {
        List<ColorRecipe> recipes = new ArrayList<>(ColorRecipes.presets(includeCinema));
        recipes.addAll(snapshot.owned.values());
        return Collections.unmodifiableList(recipes);
    }

    public ColorRecipe get(String id) { return snapshot.get(id); }
    public String groupOf(String id) { return snapshot.groups.getOrDefault(id, ""); }
    public boolean hidden(String id) { return snapshot.hidden.contains(id); }

    public List<ColorRecipe> listedRecipes(boolean cinema) {
        State state = snapshot;
        List<ColorRecipe> visible = new ArrayList<>(recipes(cinema));
        visible.removeIf(r -> state.hidden.contains(r.id));
        visible.sort(java.util.Comparator.comparing((ColorRecipe r) -> !state.favorites.contains(r.id))
                .thenComparing(r -> state.groups.getOrDefault(r.id, "")));
        return visible;
    }

    public void organize(String id, String group, boolean hidden, boolean favorite) throws IOException {
        String name = group.trim();
        if (name.length() > 40 || name.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("分组名称不可超过40个字符或含控制符");
        update(state -> {
            if (state.get(id) == null) throw new IllegalArgumentException("配方已不存在");
            if (name.isEmpty()) state.groups.remove(id); else state.groups.put(id, name);
            if (hidden) state.hidden.add(id); else state.hidden.remove(id);
            if (favorite) state.favorites.add(id); else state.favorites.remove(id);
            state.changed = true;
            return null;
        });
    }
    public boolean isFavorite(String id) { return snapshot.favorites.contains(id); }
    public ColorRecipe workingLook() { return snapshot.workingLook; }

    public ColorRecipe workingLook(LensProfile profile) {
        return workingLook(profile, null);
    }

    /** Resolve a lens-specific draft before falling back to the latest generic look. */
    public ColorRecipe workingLook(LensProfile profile, ColorRecipe pendingGlobal) {
        State current = snapshot;
        return current.lensLooks.getOrDefault(profile, pendingGlobal != null ? pendingGlobal : current.workingLook);
    }
    public Profile legacyProfile() { return snapshot.legacyProfile; }

    private static String slot(String mode, LensProfile lens) {
        return mode + "/" + lens.name();
    }

    /** Resolve this mode/lens first. Only ordinary photo inherits the pre-40005 draft. */
    public ColorRecipe workingLook(String mode, LensProfile lens, String styleId) {
        return workingLook(mode, lens, styleId, null);
    }

    public ColorRecipe workingLook(String mode, LensProfile lens, String styleId, ColorRecipe pendingGeneric) {
        State state = snapshot;
        String key = slot(mode, lens);
        if (styleId != null) return state.styleDrafts.get(key + "/" + styleId);
        ColorRecipe selected = state.modeDrafts.get(key);
        if (selected == null && "photo".equals(mode)) selected = state.lensLooks.get(lens);
        if (selected == null) selected = pendingGeneric;
        if (selected == null) selected = state.modeDrafts.get(slot(mode, LensProfile.UNKNOWN));
        return selected == null && "photo".equals(mode) ? state.workingLook : selected;
    }

    public void saveWorkingLook(String mode, LensProfile lens, ColorRecipe look) throws IOException {
        String key = slot(mode, lens);
        String style = look.baseLutId == null ? "original" : look.baseLutId;
        update(state -> {
            if (!look.equals(state.modeDrafts.put(key, look))) state.changed = true;
            if (look.id.equals(style) && !look.equals(state.styleDrafts.put(key + "/" + style, look))) state.changed = true;
            return null;
        });
    }

    /** A complete validated snapshot of this catalog for user-initiated document exchange. */
    public String backup() throws IOException { return update(State::encode); }

    public static String validateBackup(String json) {
        return validateBackup(json, ColorRecipes::presetAssetSha256);
    }

    public String validateAvailableBackup(String json) { return validateBackup(json, assets); }

    public static String validateBackup(String json, ColorRecipes.AssetResolver assets) {
        State state = State.decode(ProfileJson.read(json, MAX_STORE_LENGTH));
        for (ColorRecipe recipe : referencedRecipes(state)) validateAsset(recipe, assets);
        return state.encode();
    }

    private static Set<ColorRecipe> referencedRecipes(State state) {
        Set<ColorRecipe> recipes = new LinkedHashSet<>(state.owned.values());
        recipes.addAll(state.lensLooks.values());
        recipes.addAll(state.modeDrafts.values());
        recipes.addAll(state.styleDrafts.values());
        if (state.workingLook != null) recipes.add(state.workingLook);
        return recipes;
    }

    public Set<String> referencedLutIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (ColorRecipe recipe : referencedRecipes(snapshot)) {
            if (recipe.baseLutId != null) ids.add(recipe.baseLutId);
        }
        return ids;
    }

    private static void validateAsset(ColorRecipe recipe, ColorRecipes.AssetResolver assets) {
        if (recipe.baseLutId != null && !Objects.equals(recipe.baseLutSha256, assets.knownSha256(recipe.baseLutId)))
            throw new IllegalArgumentException("Backup references an unavailable LUT: " + recipe.baseLutId);
    }

    public void restoreBackup(String json, String expected) throws IOException {
        String verified = validateAvailableBackup(json);
        synchronized (PROCESS_LOCK) {
            try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock lock = channel.lock()) {
                if (!lock.isValid() || !read(file).encode().equals(expected))
                    throw new IOException("配方库已变更，请重新确认恢复");
                write(file, verified);
                snapshot = State.decode(ProfileJson.read(verified, MAX_STORE_LENGTH));
            }
        }
    }

    public ColorRecipe saveCurrent(String name, ColorRecipe look) throws IOException {
        Objects.requireNonNull(look, "look");
        return update(state -> add(state, name, look));
    }

    public ColorRecipe rename(String id, String name) throws IOException {
        return update(state -> {
            ColorRecipe owned = state.owned.get(id);
            if (owned == null) return null;
            ColorRecipe renamed = owned.withIdentity(id, name);
            if (!renamed.equals(owned)) {
                state.owned.put(id, renamed);
                if (state.workingLook != null && id.equals(state.workingLook.id)) {
                    state.workingLook = state.workingLook.withIdentity(id, renamed.name);
                }
                state.lensLooks.replaceAll((lens, look) -> id.equals(look.id) ? look.withIdentity(id, renamed.name) : look);
                state.modeDrafts.replaceAll((key, look) -> id.equals(look.id) ? look.withIdentity(id, renamed.name) : look);
                state.styleDrafts.replaceAll((key, look) -> id.equals(look.id) ? look.withIdentity(id, renamed.name) : look);
                state.changed = true;
            }
            return renamed;
        });
    }

    public ColorRecipe copy(String id, String name) throws IOException {
        return update(state -> {
            ColorRecipe source = state.get(id);
            return source == null ? null : add(state, name, source);
        });
    }

    public boolean favorite(String id, boolean favorite) throws IOException {
        return update(state -> {
            if (state.get(id) == null) return false;
            state.changed = favorite ? state.favorites.add(id) : state.favorites.remove(id);
            return true;
        });
    }

    public boolean delete(String id) throws IOException {
        return update(state -> {
            if (state.owned.remove(id) == null) return false;
            state.favorites.remove(id);
            state.groups.remove(id);
            state.hidden.remove(id);
            if (state.workingLook != null && id.equals(state.workingLook.id)) state.workingLook = null;
            state.lensLooks.values().removeIf(look -> id.equals(look.id));
            state.modeDrafts.values().removeIf(look -> id.equals(look.id));
            state.styleDrafts.values().removeIf(look -> id.equals(look.id));
            state.changed = true;
            return true;
        });
    }

    /** Save the complete photo draft, or clear it when leaving the personal look. */
    public void saveWorkingLook(ColorRecipe look) throws IOException {
        update(state -> {
            if (!Objects.equals(state.workingLook, look)) {
                state.workingLook = look;
                state.changed = true;
            }
            return null;
        });
    }

    public void saveWorkingLook(LensProfile profile, ColorRecipe look) throws IOException {
        if (profile == LensProfile.UNKNOWN) {
            saveWorkingLook(look);
            return;
        }
        update(state -> {
            if (!Objects.equals(state.lensLooks.get(profile), look)) {
                if (look == null) state.lensLooks.remove(profile);
                else state.lensLooks.put(profile, look.withLensProfile(profile.id));
                state.changed = true;
            }
            return null;
        });
    }

    /** Preserve the original PE02 configuration and initialize the working look at most once. */
    public ColorRecipe migrateLegacy(Profile legacy) throws IOException {
        Objects.requireNonNull(legacy, "legacy");
        return update(state -> {
            if (state.legacyProfile != null) return ColorRecipes.fromLegacy(state.legacyProfile);
            ColorRecipe look = ColorRecipes.fromLegacy(legacy);
            state.legacyProfile = legacy;
            if (state.workingLook == null && legacy.gr
                    && (legacy.lut == null || !legacy.lut.startsWith("gr4-cine-") || legacy.cinema)) {
                state.workingLook = look;
            }
            state.changed = true;
            return look;
        });
    }

    public String exportRecipe(String id) {
        ColorRecipe recipe = get(id);
        if (recipe == null) throw new IllegalArgumentException("Unknown recipe ID");
        return RecipeJson.encode(recipe);
    }

    public ImportResult importRecipe(String json) throws IOException {
        return importRecipe(json, assets);
    }

    public ImportResult importRecipe(String json, ColorRecipes.AssetResolver assets) throws IOException {
        Objects.requireNonNull(assets, "assets");
        ColorRecipe incoming = RecipeJson.decode(json);
        if (incoming.baseLutId != null) {
            String digest = assets.knownSha256(incoming.baseLutId);
            if (digest == null) return new ImportResult(ImportStatus.MISSING_ASSET, incoming);
            if (!incoming.baseLutSha256.equals(digest)) return new ImportResult(ImportStatus.ASSET_MISMATCH, incoming);
        }
        return update(state -> {
            ColorRecipe existing = state.get(incoming.id);
            if (existing != null) {
                ImportStatus status = existing.equals(incoming) ? ImportStatus.ALREADY_PRESENT : ImportStatus.ID_CONFLICT;
                return new ImportResult(status, incoming);
            }
            requireSpace(state);
            state.owned.put(incoming.id, incoming);
            state.changed = true;
            return new ImportResult(ImportStatus.IMPORTED, incoming);
        });
    }

    private static ColorRecipe add(State state, String name, ColorRecipe look) throws IOException {
        requireSpace(state);
        ColorRecipe saved;
        do {
            saved = look.withIdentity("user-" + UUID.randomUUID(), name);
        } while (state.get(saved.id) != null);
        state.owned.put(saved.id, saved);
        state.changed = true;
        return saved;
    }

    private static void requireSpace(State state) throws IOException {
        if (state.owned.size() >= MAX_OWNED) throw new IOException("Color recipe catalog is full");
    }

    private interface Change<T> { T apply(State state) throws IOException; }

    private <T> T update(Change<T> change) throws IOException {
        // JVM file locks throw on overlapping handles in this process, so serialize their acquisition here.
        synchronized (PROCESS_LOCK) {
            try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock lock = channel.lock()) {
                if (!lock.isValid()) throw new IOException("Color recipe storage lock is unavailable");
                State state = read(file);
                T result = change.apply(state);
                if (state.changed) write(file, state.encode());
                snapshot = state;
                return result;
            }
        }
    }

    private static State read(Path file) throws IOException {
        if (Files.notExists(file)) return new State();
        StringBuilder json = new StringBuilder(4096);
        try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            char[] buffer = new char[4096];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (json.length() + count > MAX_STORE_LENGTH) throw new IOException("Color recipe catalog is too large");
                json.append(buffer, 0, count);
            }
        }
        try {
            return State.decode(ProfileJson.read(json.toString(), MAX_STORE_LENGTH));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid color recipe catalog: " + e.getMessage(), e);
        }
    }

    private static void write(Path file, String json) throws IOException {
        if (json.length() > MAX_STORE_LENGTH) throw new IOException("配方库超出可保存的容量");
        Path temporary = Files.createTempFile(file.getParent(), ".pe03-recipes-", ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(temporary.toFile())) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static ColorRecipe builtin(String id) {
        return ColorRecipes.original().id.equals(id) ? ColorRecipes.original() : ColorRecipes.preset(id);
    }

    private static final class State {
        final Map<String, ColorRecipe> modeDrafts = new LinkedHashMap<>();
        final Map<String, ColorRecipe> styleDrafts = new LinkedHashMap<>();
        final Map<String, ColorRecipe> owned = new LinkedHashMap<>();
        final Set<String> favorites = new LinkedHashSet<>();
        final Map<String,String> groups = new LinkedHashMap<>();
        final Set<String> hidden = new LinkedHashSet<>();
        final Map<LensProfile, ColorRecipe> lensLooks = new EnumMap<>(LensProfile.class);
        ColorRecipe workingLook;
        Profile legacyProfile;
        boolean changed;

        ColorRecipe get(String id) {
            ColorRecipe recipe = builtin(id);
            return recipe == null ? owned.get(id) : recipe;
        }

        String encode() {
            StringBuilder json = new StringBuilder(4096).append("{\"schema\":").append(STORE_SCHEMA)
                .append(",\"legacy_profile\":").append(legacyProfile == null ? "null" : RecipeJson.quote(legacyProfile.encode()))
                .append(",\"working_look\":").append(workingLook == null ? "null" : RecipeJson.encode(workingLook));
            if (!lensLooks.isEmpty()) {
                json.append(",\"lens_working_looks\":{");
                boolean firstLens = true;
                for (Map.Entry<LensProfile, ColorRecipe> lens : lensLooks.entrySet()) {
                    if (!firstLens) json.append(',');
                    firstLens = false;
                    json.append(RecipeJson.quote(lens.getKey().id)).append(':').append(RecipeJson.encode(lens.getValue()));
                }
                json.append('}');
            }
            appendDrafts(json, "mode_drafts", modeDrafts);
            appendDrafts(json, "style_drafts", styleDrafts);
            if (!groups.isEmpty() || !hidden.isEmpty()) {
                json.append(",\"organization\":[");
                Set<String> ids = new LinkedHashSet<>(groups.keySet());
                ids.addAll(hidden);
                boolean initial = true;
                for (String id : ids) {
                    if (!initial) json.append(',');
                    initial = false;
                    json.append('[').append(RecipeJson.quote(id)).append(',')
                        .append(RecipeJson.quote(groups.getOrDefault(id, ""))).append(',').append(hidden.contains(id)).append(']');
                }
                json.append(']');
            }
            json.append(",\"owned\":[");
            boolean first = true;
            for (ColorRecipe recipe : owned.values()) {
                if (!first) json.append(',');
                first = false;
                json.append(RecipeJson.encode(recipe));
            }
            json.append("],\"favorites\":[");
            first = true;
            for (String id : favorites) {
                if (!first) json.append(',');
                first = false;
                json.append(RecipeJson.quote(id));
            }
            return json.append("]}").toString();
        }

        private static void appendDrafts(StringBuilder json, String name, Map<String, ColorRecipe> drafts) {
            if (drafts.isEmpty()) return;
            json.append(',').append(RecipeJson.quote(name)).append(":{");
            boolean first = true;
            for (Map.Entry<String, ColorRecipe> item : drafts.entrySet()) {
                if (!first) json.append(',');
                first = false;
                json.append(RecipeJson.quote(item.getKey())).append(':').append(RecipeJson.encode(item.getValue()));
            }
            json.append('}');
        }

        @SuppressWarnings("unchecked")
        private static void readDrafts(Map<String, Object> root, String name, Map<String, ColorRecipe> out,
                boolean perStyle) {
            if (!root.containsKey(name)) return;
            Map<String, Object> drafts = RecipeJson.field(root, name, Map.class);
            for (Map.Entry<String, Object> item : drafts.entrySet()) {
                String[] key = item.getKey().split("/", -1);
                if (key.length != (perStyle ? 3 : 2) || !("photo".equals(key[0]) || "portrait".equals(key[0])
                        || "video".equals(key[0])) || !(item.getValue() instanceof Map))
                    throw new IllegalArgumentException("Invalid mode draft");
                LensProfile lens = LensProfile.valueOf(key[1]);
                ColorRecipe recipe = RecipeJson.decode((Map<String, Object>)item.getValue());
                if (!Objects.equals(lens.id, recipe.lensProfileId) || perStyle &&
                        !key[2].equals(recipe.baseLutId == null ? "original" : recipe.baseLutId))
                    throw new IllegalArgumentException("Draft owner mismatch");
                out.put(item.getKey(), recipe);
            }
        }

        @SuppressWarnings("unchecked")
        static State decode(Map<String, Object> root) {
            if (RecipeJson.field(root, "schema", Integer.class) != STORE_SCHEMA) {
                throw new IllegalArgumentException("Unsupported catalog schema");
            }
            State state = new State();
            readDrafts(root, "mode_drafts", state.modeDrafts, false);
            readDrafts(root, "style_drafts", state.styleDrafts, true);
            String legacy = RecipeJson.nullable(root, "legacy_profile", String.class);
            if (legacy != null) state.legacyProfile = Profile.parse(legacy);
            Map<String, Object> working = RecipeJson.nullable(root, "working_look", Map.class);
            if (working != null) state.workingLook = RecipeJson.decode(working);
            if (root.containsKey("lens_working_looks")) {
                Map<String, Object> looks = RecipeJson.field(root, "lens_working_looks", Map.class);
                for (Map.Entry<String, Object> entry : looks.entrySet()) {
                    LensProfile profile = LensProfile.fromId(entry.getKey());
                    if (profile == LensProfile.UNKNOWN || !(entry.getValue() instanceof Map)) {
                        throw new IllegalArgumentException("Invalid lens working look");
                    }
                    state.lensLooks.put(profile, RecipeJson.decode((Map<String, Object>) entry.getValue()).withLensProfile(profile.id));
                }
            }
            List<?> owned = RecipeJson.field(root, "owned", List.class);
            if (owned.size() > MAX_OWNED) throw new IllegalArgumentException("Color recipe catalog is too large");
            for (Object value : owned) {
                if (!(value instanceof Map)) throw new IllegalArgumentException("Invalid color recipe catalog entry");
                ColorRecipe recipe = RecipeJson.decode((Map<String, Object>) value);
                if (state.get(recipe.id) != null) throw new IllegalArgumentException("Repeated or reserved recipe ID");
                state.owned.put(recipe.id, recipe);
            }
            for (Object value : RecipeJson.field(root, "favorites", List.class)) {
                if (!(value instanceof String) || state.get((String) value) == null || !state.favorites.add((String) value)) {
                    throw new IllegalArgumentException("Invalid color recipe favorite");
                }
            }
            if (root.containsKey("organization")) {
                Set<String> seen = new LinkedHashSet<>();
                for (Object item : RecipeJson.field(root,"organization",List.class)) {
                    if (!(item instanceof List)) throw new IllegalArgumentException("Invalid organization");
                    List<?> row = (List<?>)item;
                    if (row.size()!=3 || !(row.get(0) instanceof String) || !(row.get(1) instanceof String)
                            || !(row.get(2) instanceof Boolean)) throw new IllegalArgumentException("Invalid organization row");
                    String id=(String)row.get(0), group=(String)row.get(1);
                    if (state.get(id)==null || !seen.add(id) || group.length()>40 || group.chars().anyMatch(Character::isISOControl))
                        throw new IllegalArgumentException("Invalid catalog group");
                    if (!group.isEmpty()) state.groups.put(id,group);
                    if (Boolean.TRUE.equals(row.get(2))) state.hidden.add(id);
                }
            }
            return state;
        }
    }
}
