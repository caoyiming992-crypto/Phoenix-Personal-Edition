package org.phoenixpersonal.gr.capture;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.phoenixpersonal.gr.color.*;

/** Immutable, camera-private copies of explicitly imported display-sRGB 64-cube PNGs. */
public final class PersonalLuts implements ColorRecipes.AssetResolver {
    private static final String PREFIX = "png-";
    private static final String HEADER = "Phoenix-Personal-LUTs-v1";
    private static final int LIMIT = 128;
    private final Path directory;

    public PersonalLuts(File files) { directory = files.toPath().resolve("phoenix-personal-luts"); }

    static boolean personal(String id) {
        return id != null && id.length() == 68 && id.startsWith(PREFIX) && id.substring(4).matches("[0-9a-f]{64}");
    }

    private Path path(String id) { return directory.resolve(id + ".png"); }

    @Override public String knownSha256(String id) {
        if (!personal(id)) return ColorRecipes.presetAssetSha256(id);
        return Files.isRegularFile(path(id)) ? id.substring(4) : null;
    }

    InputStream open(ColorRecipe recipe) throws IOException {
        if (!personal(recipe.baseLutId) || !recipe.baseLutId.substring(4).equals(recipe.baseLutSha256))
            throw new IOException("个人 LUT 身份与配方不符");
        return Files.newInputStream(path(recipe.baseLutId));
    }

    /** Called only on the first catalog open in this process, before the first camera session. */
    void reclaimUnreferenced(Set<String> referenced) throws IOException {
        if (!Files.isDirectory(directory)) return;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
            for (Path f : files) {
                String name = f.getFileName().toString();
                if (name.matches("[.]import-[0-9]+[.]tmp") && Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
                    Files.delete(f);
                } else if (name.matches("[.]restore-[0-9]+") && Files.isDirectory(f, LinkOption.NOFOLLOW_LINKS)) {
                    try (DirectoryStream<Path> staged = Files.newDirectoryStream(f)) {
                        for (Path item : staged)
                            if (personal(item.getFileName().toString()) && Files.isRegularFile(item, LinkOption.NOFOLLOW_LINKS))
                                Files.delete(item);
                    }
                    try { Files.delete(f); } catch (DirectoryNotEmptyException unknown) {
                        // Keep files outside our staging format.
                    }
                } else if (name.endsWith(".png")) {
                    String id = name.substring(0,name.length()-4);
                    if (personal(id) && !referenced.contains(id)) Files.delete(f);
                }
            }
        }
    }

    private static String inspect(byte[] png) throws IOException {
        ByteBuffer data = ByteBuffer.wrap(png);
        if (png.length < 45 || data.getLong(0) != 0x89504e470d0a1a0aL || data.getInt(8) != 13
                || data.getInt(12) != 0x49484452 || data.getInt(16) != 512 || data.getInt(20) != 512
                || png[24] != 8 || (png[25] != 2 && png[25] != 6))
            throw new IOException("请选择 512×512、8 位 RGB 的 64³ sRGB PNG 图集");
        int offset = 8;
        boolean end = false;
        while (offset <= png.length - 12) {
            int length = data.getInt(offset), type = data.getInt(offset + 4);
            if (length < 0 || length > png.length - offset - 12) throw new IOException("PNG 数据不完整");
            CRC32 crc = new CRC32(); crc.update(png, offset + 4, length + 4);
            if ((int)crc.getValue() != data.getInt(offset + 8 + length)) throw new IOException("PNG CRC 错误");
            if (type == 0x6163544c || type == 0x69434350 || type == 0x65584966 || type == 0x63494350
                    || type == 0x67414d41 && (length != 4 || data.getInt(offset + 8) != 45455))
                throw new IOException("个人 LUT 仅接收静态 sRGB 图集，请按标准 sRGB 导出");
            if (type == 0x6348524d) {
                int[] srgb = {31270,32900,64000,33000,30000,60000,15000,6000};
                if (length != 32) throw new IOException("PNG 色度表不完整");
                for (int i=0; i<srgb.length; i++)
                    if (data.getInt(offset + 8 + i*4) != srgb[i]) throw new IOException("PNG 色度不是标准 sRGB");
            }
            offset += length + 12;
            if (type == 0x49454e44) { end = length == 0 && offset == png.length; break; }
        }
        if (!end) throw new IOException("PNG 缺少完整结尾");
        for (int pixel : PreviewExperiment.decodeAtlas(png))
            if ((pixel >>> 24) != 255) throw new IOException("LUT 含透明像素");
        return PREFIX + PreviewExperiment.sha256(png);
    }

    public ColorRecipe importPng(InputStream in, String name, ColorRecipeStore store) throws IOException {
        byte[] png = PreviewExperiment.readAtlas(in);
        String id = inspect(png);
        ColorRecipe existing = store.get(id);
        ColorRecipe look = new ColorRecipe(id, name, id, id.substring(4), 100, ColorParams.neutral(),
                null, ColorRecipe.SpaceEffects.DEFAULT);
        Files.createDirectories(directory);
        boolean added = !Files.exists(path(id));
        Path tmp = Files.createTempFile(directory, ".import-", ".tmp");
        try {
            Files.write(tmp, png);
            // Equal names represent byte-identical input. Reimport also repairs a damaged private copy.
            Files.move(tmp, path(id), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (existing != null && id.equals(existing.baseLutId) && look.baseLutSha256.equals(existing.baseLutSha256))
                return existing;
            ColorRecipeStore.ImportResult result = store.importRecipe(RecipeJson.encode(look), this);
            if (result.status != ColorRecipeStore.ImportStatus.IMPORTED && result.status != ColorRecipeStore.ImportStatus.ALREADY_PRESENT)
                throw new IOException("个人 LUT 配方登记失败：" + result.status);
            return result.recipe;
        } catch (IOException | RuntimeException error) {
            if (added) Files.deleteIfExists(path(id));
            throw error;
        } finally { Files.deleteIfExists(tmp); }
    }

    /** One portable ZIP contains only assets referenced by this exact validated camera catalog snapshot. */
    public void exportZip(OutputStream out, String catalog) throws IOException {
        Set<String> ids = new TreeSet<>();
        ColorRecipeStore.validateBackup(catalog, id -> {
            if (personal(id)) ids.add(id);
            return knownSha256(id);
        });
        if (ids.size() > LIMIT) throw new IOException("当前相机归档最多可包含 " + LIMIT + " 个独立 LUT");
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(HEADER + "/catalog.json"));
            zip.write(catalog.getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            for (String id : ids) {
                byte[] png;
                try (InputStream input = Files.newInputStream(path(id))) { png = PreviewExperiment.readAtlas(input); }
                if (!id.substring(4).equals(PreviewExperiment.sha256(png))) throw new IOException("个人 LUT 文件已损坏：" + id);
                zip.putNextEntry(new ZipEntry(HEADER + "/" + id + ".png")); zip.write(png); zip.closeEntry();
            }
        }
    }

    /** Read on the serial catalog I/O worker. The catalog changes only after user confirmation. */
    public String readZip(InputStream source, String confirmedCatalog, ColorRecipeStore store, String previous) throws IOException {
        Files.createDirectories(directory);
        Path staged = Files.createTempDirectory(directory, ".restore-");
        Map<String,Path> incoming = new LinkedHashMap<>();
        String catalog = null;
        try (ZipInputStream zip = new ZipInputStream(source)) {
            for (ZipEntry e; (e=zip.getNextEntry()) != null;) {
                String key=e.getName();
                if (key.equals(HEADER + "/catalog.json") && catalog == null) {
                    byte[] data = PreviewExperiment.readAtlas(zip);
                    catalog = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
                } else {
                    if (!key.startsWith(HEADER + "/") || !key.endsWith(".png"))
                        throw new IOException("未知的个人 LUT 归档成员");
                    String id = key.substring(HEADER.length()+1,key.length()-4);
                    if (!personal(id) || incoming.containsKey(id) || incoming.size() >= LIMIT)
                        throw new IOException("个人 LUT 归档成员无效或过多");
                    byte[] data = PreviewExperiment.readAtlas(zip);
                    if (!id.equals(inspect(data))) throw new IOException("个人 LUT 归档摘要不符");
                    Path tmp = staged.resolve(id); incoming.put(id,tmp); Files.write(tmp,data);
                }
            }
            if (catalog == null) throw new IOException("个人 LUT 归档缺少配方");
            Set<String> used = new HashSet<>();
            String checked = ColorRecipeStore.validateBackup(catalog,id -> {
                if (!personal(id)) return ColorRecipes.presetAssetSha256(id);
                used.add(id);
                return incoming.containsKey(id) ? id.substring(4) : null;
            });
            if (!used.equals(incoming.keySet())) throw new IOException("存在无配方引用的 LUT");
            if (confirmedCatalog == null) return checked;
            if (!confirmedCatalog.equals(checked)) throw new IOException("所选备份已变更，请重新选择");
            // Keep restoration additive. Already accepted shots can still open the original bytes.
            List<Path> added = new ArrayList<>();
            try {
                for (Map.Entry<String,Path> e : incoming.entrySet()) {
                    Path target = path(e.getKey());
                    boolean fresh = !Files.exists(target);
                    Files.move(e.getValue(),target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                    if (fresh) added.add(target);
                }
                store.restoreBackup(checked,previous);
            } catch (IOException | RuntimeException error) {
                for (Path path : added) Files.deleteIfExists(path);
                throw error;
            }
            return checked;
        } finally {
            for (Path f : incoming.values()) Files.deleteIfExists(f);
            Files.deleteIfExists(staged);
        }
    }
}
