package org.phoenixpersonal.gr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.text.InputFilter;
import android.util.Log;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.phoenixpersonal.gr.addon.AddonActivity;
import org.phoenixpersonal.gr.addon.CubePack;
import org.phoenixpersonal.gr.addon.RecipeCube;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.color.ColorRecipeStore;
import org.phoenixpersonal.gr.color.ColorRecipes;
import org.phoenixpersonal.gr.color.RecipeJson;

/** Local recipe management and explicit document exchange. Camera selection remains native. */
public final class RecipeLibraryActivity extends Activity {
    private static final String TAG = "PhoenixRecipe";
    private static final int IMPORT = 301, EXPORT_JSON = 302, EXPORT_CUBE = 303;
    private static final ExecutorService DOCUMENTS = Executors.newSingleThreadExecutor();
    private LinearLayout content;
    private ColorRecipeStore store;
    private ColorRecipe pending;
    private int picker;
    private int workCount;
    private boolean cinema;
    private org.phoenixpersonal.gr.capture.DocumentExchange catalogBackup;
    private org.phoenixpersonal.gr.palette.PhoenixUi.Colors appearance;

    @Override protected void onCreate(Bundle state) {
        if (org.phoenixpersonal.gr.palette.PhoenixUi.dark(this)) setTheme(android.R.style.Theme_Material_NoActionBar);
        super.onCreate(state);
        appearance = org.phoenixpersonal.gr.palette.PhoenixUi.colors(this);
        try { org.phoenixpersonal.gr.palette.CameraUiOptions.shareOnFirstLaunch(this); }
        catch (SecurityException | IllegalArgumentException e) {
            Log.w(TAG, "Camera UI options grant unavailable");
            android.widget.Toast.makeText(this, "系统未允许相机读取个人界面设置", android.widget.Toast.LENGTH_LONG).show();
        }
        if (org.phoenixpersonal.gr.palette.CameraUiOptions.ACTION.equals(getIntent().getAction())) {
            startActivity(new Intent(this, CameraSettingsActivity.class));
            finish();
            return;
        }
        if (state != null) {
            cinema = state.getBoolean("cinema");
            picker = state.getInt("picker");
            String encoded = state.getString("export");
            if (encoded != null) pending = RecipeJson.decode(encoded);
        }
        catalogBackup = new org.phoenixpersonal.gr.capture.DocumentExchange(this, DOCUMENTS,
                "addon-recipes", 350, org.phoenixpersonal.gr.capture.DocumentExchange.catalog(() -> store),
                () -> render("已恢复独立配方库"));
        catalogBackup.restoreState(state);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        ScrollView page = new ScrollView(this);
        page.setBackgroundColor(appearance.page);
        page.addView(content);
        setContentView(page);
        perform(() -> {
            store = ColorRecipeStore.open(new File(getFilesDir(), "phoenix-pe03-recipes.json"));
            File previous = new File(getFilesDir(), "phoenix-pe02-gr-profile");
            if (previous.isFile() && store.legacyProfile() == null) {
                store.migrateLegacy(new GrSettings(previous).load().current);
            }
            return "";
        });
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (catalogBackup != null) catalogBackup.saveState(state);
        state.putBoolean("cinema", cinema);
        state.putInt("picker", picker);
        if (pending != null) state.putString("export", RecipeJson.encode(pending));
    }

    private void render(String message) {
        content.removeAllViews();
        text("摄影配方", 28);
        button("相机界面设置", true, () -> startActivity(new Intent(this, CameraSettingsActivity.class)));
        if (!message.isEmpty()) text(message, 14);
        if (workCount != 0 || picker != 0) return;
        if (store == null) {
            button("原生 GR 工具", () -> startActivity(new Intent(this, AddonActivity.class)));
            return;
        }
        ColorRecipe look = current();
        text(look.name + " · " + look.strengthPercent + "%", 20);
        button("选择配方", this::choose);
        button("整理配方列表", () -> org.phoenixpersonal.gr.capture.CatalogOrganizer.open(this,store,DOCUMENTS,()->render("")));
        button("调整原生强度值", () -> strength(look));
        button("保存为新配方", () -> name("保存配方", look.name, value -> perform(() -> {
            store.saveWorkingLook(store.saveCurrent(value, look));
            return "已保存";
        })));
        if (store.get(look.id) != null && !"original".equals(look.id)) {
            button("收藏与管理", () -> manage(look));
        }
        button("恢复配方默认值", () -> apply(look.resetAdjustments()));
        button("导入配方 JSON", () -> launchPicker(IMPORT, null, new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")));
        button("备份独立配方库", () -> catalogBackup.choose(false));
        button("恢复独立配方库", () -> catalogBackup.choose(true));
        button("导出配方 JSON", () -> createDocument(EXPORT_JSON, look, ".json", "application/json"));
        button("生成可导入相机的 .cube", () -> createDocument(EXPORT_CUBE, look, ".cube", "application/octet-stream"));
        button("原生 GR 工具", () -> startActivity(new Intent(this, AddonActivity.class)));
    }

    private ColorRecipe current() {
        ColorRecipe working = store.workingLook();
        return working == null ? ColorRecipes.original() : working;
    }

    private void choose() {
        List<ColorRecipe> looks = new ArrayList<>();
        looks.add(ColorRecipes.original());
        looks.addAll(store.listedRecipes(cinema));
        String[] labels = new String[looks.size()];
        for (int i = 0; i < labels.length; i++) {
            ColorRecipe item = looks.get(i);
            labels[i] = org.phoenixpersonal.gr.capture.CatalogOrganizer.label(store,item) + " · " + item.strengthPercent + "%";
        }
        new AlertDialog.Builder(this).setTitle("选择配方").setItems(labels, (dialog, i) -> apply(looks.get(i)))
                .setNeutralButton(cinema ? "隐藏电影风格" : "显示电影风格", (dialog, i) -> {
                    cinema = !cinema;
                    choose();
                }).setNegativeButton("取消", null).show();
    }

    private void apply(ColorRecipe look) {
        perform(() -> {
            store.saveWorkingLook(look);
            return "已更新配方";
        });
    }

    private void manage(ColorRecipe look) {
        boolean favorite = store.isFavorite(look.id);
        boolean owned = ColorRecipes.preset(look.id) == null;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(favorite ? "取消收藏" : "收藏");
        actions.add(() -> perform(() -> { store.favorite(look.id, !favorite); return "已更新收藏"; }));
        labels.add("复制");
        actions.add(() -> name("复制配方", look.name, value -> perform(() -> {
            store.saveWorkingLook(store.saveCurrent(value, look));
            return "已复制";
        })));
        if (owned) {
            labels.add("重命名");
            actions.add(() -> name("重命名", look.name, value -> perform(() -> {
                ColorRecipe renamed = store.rename(look.id, value);
                if (renamed == null) throw new IOException("Recipe is missing");
                return "已重命名";
            })));
            labels.add("删除已保存配方");
            actions.add(() -> new AlertDialog.Builder(this).setMessage("删除「" + look.name + "」？")
                    .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, i) -> perform(() -> {
                        if (!store.delete(look.id)) throw new IOException("Recipe is missing");
                        return "已删除";
                    })).show());
        }
        new AlertDialog.Builder(this).setTitle(look.name).setItems(labels.toArray(new String[0]),
                (dialog, i) -> actions.get(i).run()).show();
    }

    private void name(String title, String value, Consumer<String> apply) {
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(128)});
        field.setText(value);
        field.selectAll();
        new AlertDialog.Builder(this).setTitle(title).setView(field).setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, i) -> apply.accept(field.getText().toString())).show();
    }

    private void strength(ColorRecipe look) {
        SeekBar amount = new SeekBar(this);
        amount.setMax(100);
        amount.setProgress(look.strengthPercent);
        amount.setContentDescription("原生滤镜强度");
        new AlertDialog.Builder(this).setTitle("原生滤镜强度 0–100%")
                .setView(amount).setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, i) -> apply(look.withStrength(amount.getProgress()))).show();
    }

    private void createDocument(int request, ColorRecipe look, String extension, String mime) {
        ColorRecipe snapshot = request == EXPORT_JSON ? RecipeJson.portable(look, store.get(look.id)) : look;
        launchPicker(request, snapshot, new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime).putExtra(Intent.EXTRA_TITLE, "PE03-" + snapshot.id + extension));
    }

    private void launchPicker(int request, ColorRecipe look, Intent intent) {
        if (picker != 0) return;
        picker = request;
        pending = look;
        try {
            startActivityForResult(intent, request);
            render("请选择文档位置");
        } catch (ActivityNotFoundException | SecurityException failure) {
            picker = 0;
            pending = null;
            Log.w(TAG, "Document picker unavailable", failure);
            render("系统文档选择器不可用");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (catalogBackup != null && catalogBackup.result(request, result, data)) return;
        super.onActivityResult(request, result, data);
        if (picker == 0 || request != picker) return;
        picker = 0;
        ColorRecipe chosen = pending;
        pending = null;
        Uri uri = data == null ? null : data.getData();
        if (result != RESULT_OK || uri == null || !"content".equals(uri.getScheme())) {
            if (workCount == 0) render("");
            return;
        }
        if (request == IMPORT) {
            perform(() -> {
                if (store == null) throw new IOException("配方库不可用");
                byte[] bytes;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    bytes = read(in, RecipeJson.MAX_RECIPE_LENGTH * 4);
                }
                ColorRecipeStore.ImportResult imported = store.importRecipe(
                        StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
                switch (imported.status) {
                    case IMPORTED:
                    case ALREADY_PRESENT:
                        store.saveWorkingLook(imported.recipe);
                        return imported.status == ColorRecipeStore.ImportStatus.IMPORTED ? "已导入配方" : "已选择同一配方";
                    case ID_CONFLICT: return "同一 ID 的内容不同，保留本地配方。";
                    case MISSING_ASSET: return "缺少配方引用的基础 LUT。";
                    case ASSET_MISMATCH: return "基础 LUT 的摘要与配方不符。";
                    default: throw new AssertionError(imported.status);
                }
            });
        } else if (chosen != null) {
            perform(() -> request == EXPORT_JSON ? exportJson(uri, chosen) : exportCube(uri, chosen));
        } else if (workCount == 0) {
            render("导出请求已过期");
        }
    }

    private String exportJson(Uri uri, ColorRecipe look) throws IOException {
        try (OutputStream out = emptyDocument(uri)) {
            out.write(RecipeJson.encode(look).getBytes(StandardCharsets.UTF_8));
        }
        return "已保存配方 JSON";
    }

    private String exportCube(Uri uri, ColorRecipe look) throws IOException {
        CubePack original = cubeFor(look);
        if (look.params.isNeutral() && original != null) {
            try (InputStream in = getAssets().open(original.assetPath()); OutputStream out = emptyDocument(uri)) {
                copy(in, out);
            }
        } else {
            int[] base = look.baseLutId == null ? null : basePixels(look);
            File temporary = File.createTempFile("pe03-look-", ".cube", getCacheDir());
            try {
                try (BufferedWriter writer = Files.newBufferedWriter(temporary.toPath(), StandardCharsets.US_ASCII)) {
                    RecipeCube.write(look, base, writer);
                }
                try (InputStream in = Files.newInputStream(temporary.toPath()); OutputStream out = emptyDocument(uri)) {
                    copy(in, out);
                }
            } finally {
                Files.deleteIfExists(temporary.toPath());
            }
        }
        return "已生成 .cube。通过相机的自定义 LUT 从空槽导入，原生强度设置为 " + look.strengthPercent + "%。";
    }

    private CubePack cubeFor(ColorRecipe look) throws IOException {
        if (look.baseLutId == null) return null;
        String expected = ColorRecipes.presetAssetSha256(look.baseLutId);
        if (expected == null || !expected.equals(look.baseLutSha256)) throw new IOException("基础 LUT 不匹配");
        for (CubePack cube : CubePack.values()) if (cube.style().id().equals(look.baseLutId)) return cube;
        return null; // Palette-only looks have a verified PNG and use the regular CUBE compiler.
    }

    private int[] basePixels(ColorRecipe look) throws IOException {
        byte[] png;
        try (InputStream in = getAssets().open(ColorRecipes.atlasPath(look.baseLutId))) {
            png = read(in, 2 * 1024 * 1024);
        }
        if (!look.baseLutSha256.equals(sha256(png))) throw new IOException("基础 LUT 摘要不符");
        Bitmap bitmap = BitmapFactory.decodeByteArray(png, 0, png.length);
        if (bitmap == null) throw new IOException("基础 LUT 读取失败");
        try {
            int[] pixels = new int[512 * 512];
            bitmap.getPixels(pixels, 0, 512, 0, 0, 512, 512);
            return pixels;
        } finally {
            bitmap.recycle();
        }
    }

    private OutputStream emptyDocument(Uri uri) throws IOException {
        ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(uri, "rw");
        if (fd == null) throw new IOException("无法打开目标文档");
        if (fd.getStatSize() != 0) {
            fd.close();
            throw new IOException("目标必须是可确认的空文档");
        }
        return new ParcelFileDescriptor.AutoCloseOutputStream(fd);
    }

    private static byte[] read(InputStream in, int limit) throws IOException {
        if (in == null) throw new IOException("无法打开源文档");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int count;
        while ((count = in.read(chunk)) != -1) {
            if (out.size() + count > limit) throw new IOException("源文件超过大小限制");
            out.write(chunk, 0, count);
        }
        return out.toByteArray();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] chunk = new byte[32768];
        int count;
        while ((count = in.read(chunk)) != -1) out.write(chunk, 0, count);
    }

    private static String sha256(byte[] data) {
        try {
            StringBuilder hex = new StringBuilder(64);
            for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) {
                hex.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private void text(String value, int size) {
        TextView text = new TextView(this);
        text.setTextSize(size);
        text.setTextColor(size == 14 ? appearance.secondary : appearance.ink);
        if (size >= 20) {
            text.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            text.setAccessibilityHeading(true);
        }
        text.setPadding(0, dp(8), 0, dp(8));
        text.setText(value);
        content.addView(text);
    }

    private void button(String label, Runnable action) {
        button(label, false, action);
    }

    private void button(String label, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(16);
        button.setTextColor(primary ? appearance.accent : appearance.ink);
        button.setMinHeight(dp(52));
        button.setPaddingRelative(dp(16), dp(8), dp(16), dp(8));
        button.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        button.setBackground(org.phoenixpersonal.gr.palette.PhoenixUi.action(this, appearance, primary));
        button.setOnClickListener(view -> action.run());
        LinearLayout.LayoutParams row = new LinearLayout.LayoutParams(-1, -2);
        row.topMargin = dp(6);
        content.addView(button, row);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private interface Work { String run() throws IOException; }

    private void perform(Work work) {
        workCount++;
        render("正在处理…");
        DOCUMENTS.execute(() -> {
            String status;
            try {
                status = work.run();
            } catch (IOException | IllegalArgumentException | SecurityException failure) {
                Log.w(TAG, "Recipe operation failed", failure);
                status = "操作未完成。" + failure.getMessage();
            }
            String result = status;
            runOnUiThread(() -> {
                workCount--;
                if (!isDestroyed() && workCount == 0) render(result);
            });
        });
    }
}
