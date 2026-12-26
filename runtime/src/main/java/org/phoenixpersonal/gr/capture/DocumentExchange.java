package org.phoenixpersonal.gr.capture;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Bundle;
import java.util.function.Supplier;
import org.phoenixpersonal.gr.color.ColorRecipeStore;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.Map;
import org.phoenixpersonal.gr.core.ProfileJson;
import org.json.JSONException;
import org.json.JSONObject;

/** A document chosen by the owner of this Activity can replace only the confirmed data domain. */
public final class DocumentExchange {
    public static Data catalog(ColorRecipeStore store) { return catalog(() -> store); }

    /** The library opens its catalog on the same serial executor as document I/O. */
    public static Data catalog(Supplier<ColorRecipeStore> source) {
        return new Data() {
            private ColorRecipeStore opened() throws IOException {
                ColorRecipeStore store = source.get();
                if (store == null) throw new IOException("配方库尚未打开，请重新选择备份文档");
                return store;
            }
            public String snapshot() throws IOException { return opened().backup(); }
            public String validate(String json) throws IOException { return opened().validateAvailableBackup(json); }
            public void replace(String value, String expected) throws IOException { opened().restoreBackup(value, expected); }
        };
    }
    public interface Data {
        String snapshot() throws IOException;
        String validate(String json) throws IOException;
        void replace(String checked, String expected) throws IOException;
    }
    private final Activity activity;
    private final Executor io;
    private final String domain;
    private final int request;
    private final Data data;
    private final Runnable changed;
    private int pending;

    public DocumentExchange(Activity activity, Executor io, String domain, int request, Data data, Runnable changed) {
        this.activity = activity;
        this.io = io;
        this.domain = domain;
        this.request = request;
        this.data = data;
        this.changed = changed;
    }

    private static String stateKey(String domain) { return "org.phoenixpersonal.gr.saf." + domain; }

    static int savedRequest(Bundle state, String domain, int base) {
        int code = state == null ? 0 : state.getInt(stateKey(domain), 0);
        return code == base || code == base + 1 ? code : 0;
    }

    static void saveRequest(Bundle state, String domain, int code) {
        if (code == 0) state.remove(stateKey(domain));
        else state.putInt(stateKey(domain), code);
    }

    void adoptRequest(int code) {
        if (pending == 0 && (code == request || code == request + 1)) pending = code;
    }

    public void restoreState(Bundle state) { adoptRequest(savedRequest(state, domain, request)); }
    public void saveState(Bundle state) { saveRequest(state, domain, pending); }

    public void choose(boolean restore) {
        if (pending != 0) return;
        Intent picker = new Intent(restore ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json");
        if (!restore) picker.putExtra(Intent.EXTRA_TITLE, "Phoenix-" + domain + ".json");
        pending = request + (restore ? 1 : 0);
        try { activity.startActivityForResult(picker, pending); }
        catch (ActivityNotFoundException | SecurityException e) { pending = 0; tell(e.toString()); }
    }

    public boolean result(int code, int result, Intent intent) {
        if (pending == 0 || code != pending) return false;
        pending = 0;
        Uri uri = intent == null ? null : intent.getData();
        if (result != Activity.RESULT_OK || uri == null || !"content".equals(uri.getScheme())) return true;
        io.execute(() -> {
            try {
                String current = data.snapshot();
                if (code == request) {
                    byte[] document = new JSONObject().put("phoenix_backup", 1).put("domain", domain)
                            .put("data", current).toString().getBytes(StandardCharsets.UTF_8);
                    ParcelFileDescriptor file = activity.getContentResolver().openFileDescriptor(uri, "rw");
                    if (file == null) throw new IOException("无法打开目标文档");
                    try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(file)) {
                        if (file.getStatSize() != 0) throw new IOException("请选择新的空文档");
                        out.write(document);
                    }
                    tell("备份已写入 " + domain);
                } else {
                    Map<String, Object> document = ProfileJson.read(read(uri), 1048576);
                    if (!Integer.valueOf(1).equals(document.get("phoenix_backup")) || !domain.equals(document.get("domain"))
                            || !(document.get("data") instanceof String))
                        throw new IOException("请选择相同类别的 Phoenix 备份");
                    String checked = data.validate((String)document.get("data"));
                    activity.runOnUiThread(() -> {
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        new AlertDialog.Builder(activity).setTitle("恢复备份")
                            .setMessage("将替换此类别的当前设置或配方：" + domain + "。建议先导出当前版本。")
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton("恢复", (dialog, which) -> io.execute(() -> {
                                try {
                                    data.replace(checked, current);
                                    activity.runOnUiThread(() -> {
                                        if (!activity.isDestroyed()) changed.run();
                                    });
                                    tell("已恢复 " + domain);
                                } catch (IOException | RuntimeException e) { tell(e.toString()); }
                            })).show();
                    });
                }
            } catch (IOException | JSONException | RuntimeException e) { tell(e.toString()); }
        });
        return true;
    }

    private String read(Uri uri) throws IOException {
        try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法读取备份");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) != -1;) {
                if (bytes.size() + n > 1048576) throw new IOException("超出备份容量");
                bytes.write(buffer, 0, n);
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        }
    }

    private void tell(String text) {
        activity.runOnUiThread(() -> {
            if (!activity.isDestroyed()) Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
        });
    }
}
