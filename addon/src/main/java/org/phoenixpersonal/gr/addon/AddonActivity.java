package org.phoenixpersonal.gr.addon;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.phoenixpersonal.gr.GrActivity;

/** Exports original CUBEs through the system picker and links to the shared SDR editor. */
public final class AddonActivity extends Activity {
    private static final int SAVE_CUBE = 2210;
    private static final String PENDING_CUBE = "pending_cube";
    private static final ExecutorService EXPORT = Executors.newSingleThreadExecutor();
    private CubePack pending;
    private TextView status;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null && state.getString(PENDING_CUBE) != null) {
            pending = CubePack.valueOf(state.getString(PENDING_CUBE));
        }

        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        rows.setPadding(padding, padding, padding, padding);
        TextView title = new TextView(this);
        title.setText("Phoenix GR");
        title.setTextSize(28);
        rows.addView(title);
        TextView guide = new TextView(this);
        guide.setText("保存需要的 .cube 文件。在 Phoenix 相机的「高级设置 → 自定义 LUT」从空槽导入。"
                + "回到普通拍照的滤镜面板，点 GR 选择风格和强度。");
        rows.addView(guide);
        Button export = new Button(this);
        export.setText("保存 LUT 文件");
        export.setOnClickListener(view -> chooseCube());
        rows.addView(export);
        Button editor = new Button(this);
        editor.setText("打开 SDR 照片编辑器");
        editor.setOnClickListener(view -> startActivity(new Intent(this, GrActivity.class)));
        rows.addView(editor);
        status = new TextView(this);
        rows.addView(status);
        ScrollView page = new ScrollView(this);
        page.addView(rows);
        setContentView(page);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (pending != null) state.putString(PENDING_CUBE, pending.name());
    }

    private void chooseCube() {
        CubePack[] cubes = CubePack.values();
        String[] choices = new String[cubes.length];
        for (int index = 0; index < cubes.length; index++) choices[index] = cubes[index].style().label();
        new AlertDialog.Builder(this).setTitle("选择要保存的 LUT").setItems(choices, (dialog, index) -> {
            pending = cubes[index];
            Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_TITLE, pending.filename());
            startActivityForResult(save, SAVE_CUBE);
        }).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SAVE_CUBE) return;
        CubePack chosen = pending;
        pending = null;
        Uri destination = data == null ? null : data.getData();
        if (result != RESULT_OK || chosen == null || destination == null
                || !"content".equals(destination.getScheme())) return;
        status.setText("正在保存 " + chosen.filename());
        EXPORT.execute(() -> {
            String message;
            try (InputStream source = getAssets().open(chosen.assetPath());
                 OutputStream out = getContentResolver().openOutputStream(destination, "w")) {
                if (out == null) throw new IOException("Document provider did not return an output stream");
                byte[] buffer = new byte[32768];
                int count;
                while ((count = source.read(buffer)) != -1) out.write(buffer, 0, count);
                message = "已保存 " + chosen.filename();
            } catch (IOException | SecurityException failure) {
                Log.w("PhoenixGrAddon", "LUT export failed", failure);
                message = "保存失败。请检查目标位置后重试。";
            }
            String label = message;
            runOnUiThread(() -> { if (!isDestroyed()) status.setText(label); });
        });
    }
}
