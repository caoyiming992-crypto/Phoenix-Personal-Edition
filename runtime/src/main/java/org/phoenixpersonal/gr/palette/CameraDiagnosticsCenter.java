package org.phoenixpersonal.gr.palette;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** A user-opened panel in the current Activity window. Only its frozen receipt crosses the SAF picker. */
public final class CameraDiagnosticsCenter {
    public interface FaultInbox {
        boolean enabled();
        void setEnabled(boolean enabled);
        JSONArray snapshot();
    }

    private static final int EXPORT = 0x5ac8;
    private static final String STATE = "org.phoenixpersonal.gr.diagnostics.pending";
    private static final int MAX_ZIP = 48 * 1024;
    private static final WeakHashMap<Activity, byte[]> PENDING = new WeakHashMap<>();
    private static final Executor WRITER = Executors.newSingleThreadExecutor();
    private static CameraDiagnosticsCenter active;
    private static JSONObject lastWindow;
    private static boolean cameraExportAvailable;

    private final Activity owner;
    private final FaultInbox inbox;
    private final LinearLayout panel;
    private final CameraDiagnosticSampler sampler;
    private final TextView status;
    private final TextView receipt;
    private final ScrollView actions;
    private final Button compact, sample, resume;
    private boolean preparingExport;

    public static void enableCameraExport() { cameraExportAvailable = true; }
    public static boolean cameraAvailable() { return cameraExportAvailable; }

    public static void open(Activity owner, FaultInbox inbox) {
        if (owner.isFinishing() || owner.isDestroyed()) return;
        if (active != null) {
            if (active.owner == owner) { active.setCompact(false); return; }
            close(active.owner);
        }
        try {
            if (!"AVAILABLE".equals(CameraDiagnostics.snapshot(owner).optString("status"))) {
                tell(owner, "当前窗口无法读取本进程诊断"); return;
            }
        } catch (JSONException e) { tell(owner, "无法读取诊断记录"); return; }
        CameraDiagnosticsCenter center = new CameraDiagnosticsCenter(owner, inbox);
        active = center;
        owner.addContentView(center.panel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        center.sampler.attach();
        center.update();
    }

    private CameraDiagnosticsCenter(Activity activity, FaultInbox receipts) {
        owner = activity;
        inbox = receipts;
        sampler = new CameraDiagnosticSampler(owner, this::update);
        panel = column();
        panel.setClickable(true);
        panel.setBackground(PhoenixUi.surface(owner, PaletteAppearance.PANEL, PaletteAppearance.LINE, 24));
        int pad = dp(10);
        panel.setPadding(pad, pad, pad, pad);
        LinearLayout header = new LinearLayout(owner);
        header.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(header);
        TextView title = text(inbox == null ? "相机诊断" : "Addon 诊断");
        title.setTextSize(17);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        compact = button(header, "收起", () -> setCompact(actionsVisible()));
        button(header, "关闭", () -> close(owner));
        status = text("");
        panel.addView(status);
        actions = new ScrollView(owner);
        int screen = owner.getResources().getDisplayMetrics().heightPixels;
        panel.addView(actions, new LinearLayout.LayoutParams(-1, Math.min(dp(284), screen / 3)));
        LinearLayout controls = column();
        actions.addView(controls);
        controls.addView(text(inbox == null ? "记录来自此相机进程。采样时可收起面板并继续操作。"
                : "采样来自 Addon 设置窗口。相机窗口帧数据请在相机的摄影风格选项中导出。"));
        receipt = text("");
        controls.addView(receipt);
        button(controls, "标记刚才的故障", () -> {
            tell(owner, CameraDiagnostics.markFailure(owner) ? "已在本进程标记故障" : "当前无法标记");
            update();
        });
        sample = button(controls, "开始 8 秒窗口采样", this::toggleSample);
        button(controls, "刷新温度", sampler::refresh);
        resume = button(controls, "确认冷却后恢复短测", () -> {
            if (!sampler.confirmResume()) tell(owner, "仍需满足冷却条件");
        });
        if (inbox != null) {
            android.widget.CheckBox receive = new android.widget.CheckBox(owner);
            receive.setTextColor(PaletteAppearance.PAPER);
            receive.setMinHeight(dp(48));
            receive.setText("接收相机故障收据");
            receive.setChecked(inbox.enabled());
            receive.setOnClickListener(v -> {
                try { inbox.setEnabled(receive.isChecked()); }
                catch (RuntimeException e) { tell(owner, "故障收据权限更新失败"); }
                receive.setChecked(inbox.enabled());
                update();
            });
            controls.addView(receive);
        }
        button(controls, "导出诊断 ZIP", this::chooseExport);
    }

    private boolean actionsVisible() { return actions.getVisibility() == View.VISIBLE; }
    private void setCompact(boolean small) {
        actions.setVisibility(small ? View.GONE : View.VISIBLE);
        compact.setText(small ? "展开" : "收起");
    }

    private void toggleSample() {
        if (sampler.isSampling()) sampler.stop();
        else {
            sampler.start();
            if (sampler.isSampling()) setCompact(true);
        }
    }

    private void update() {
        if (active != this) return;
        JSONObject window = sampler.snapshot();
        JSONObject frames = window.optJSONObject("frames");
        int n = frames == null ? 0 : frames.optInt("window_reports");
        String source;
        if (window.isNull("battery_celsius")) source = "暂无电池读数";
        else if ("broadcast".equals(window.optString("battery_source"))) source = "来源：系统电池广播";
        else if ("manual_sticky".equals(window.optString("battery_source"))) source = "来源：手动读取系统最近记录";
        else source = "来源：系统最近一次电池记录";
        status.setText(sampler.statusText() + "\n" + source + " · 窗口报告 " + n);
        resume.setEnabled(window.optBoolean("ready_to_confirm"));
        sample.setText(sampler.isSampling() ? "停止窗口采样" : "开始 8 秒窗口采样");
        try {
            JSONObject events = CameraDiagnostics.snapshot(owner);
            JSONArray list = events.optJSONArray("events");
            String summary = "本进程事件 " + (list == null ? 0 : list.length());
            if (inbox != null) summary += " · 已收相机故障 " + inbox.snapshot().length();
            receipt.setText(summary);
        } catch (JSONException e) { receipt.setText("事件计数不可用"); }
    }

    public static void close(Activity owner) {
        CameraDiagnosticsCenter view = active;
        if (view == null || view.owner != owner) return;
        active = null;
        view.sampler.close();
        JSONObject snapshot = view.sampler.snapshot();
        JSONObject frames = snapshot.optJSONObject("frames");
        if (frames != null && frames.optInt("window_reports") > 0) lastWindow = snapshot;
        if (view.panel.getParent() instanceof ViewGroup)
            ((ViewGroup) view.panel.getParent()).removeView(view.panel);
    }

    private void chooseExport() {
        if (preparingExport || PENDING.containsKey(owner)) return;
        if (sampler.isSampling()) sampler.stop();
        try {
            JSONObject events = CameraDiagnostics.snapshot(owner);
            if (!"AVAILABLE".equals(events.optString("status"))) { tell(owner, "当前无法导出"); return; }
            JSONObject manifest = DiagnosticManifest.freeze(owner, events.getString("process"), inbox);
            JSONObject window = sampler.snapshot();
            JSONObject frames = window.optJSONObject("frames");
            JSONObject previous = frames != null && frames.optInt("window_reports") == 0 ? lastWindow : null;
            JSONArray receipts = inbox == null ? null : inbox.snapshot();
            preparingExport = true;
            WRITER.execute(() -> {
                try {
                    byte[] zip = archive(manifest, events, window, previous, receipts);
                    owner.runOnUiThread(() -> openPicker(zip));
                } catch (IOException e) {
                    owner.runOnUiThread(() -> {
                        preparingExport = false;
                        if (active == this) tell(owner, "诊断包生成失败");
                    });
                }
            });
        } catch (JSONException e) { tell(owner, "无法读取诊断记录"); }
    }

    private void openPicker(byte[] zip) {
        preparingExport = false;
        if (active != this || owner.isFinishing() || owner.isDestroyed()) return;
        PENDING.put(owner, zip);
        try {
            owner.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
                    .putExtra(Intent.EXTRA_TITLE, inbox == null ? "Phoenix-camera-diagnostics.zip"
                            : "Phoenix-addon-diagnostics.zip"), EXPORT);
        } catch (ActivityNotFoundException | SecurityException e) {
            PENDING.remove(owner);
            tell(owner, "无法打开系统文档选择器");
        }
    }

    private static byte[] archive(JSONObject manifest, JSONObject events, JSONObject window, JSONObject previous,
                                  JSONArray inbox) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            entry(zip, "manifest.json", manifest);
            entry(zip, "events.json", events);
            entry(zip, "thermal-window.json", window);
            if (previous != null) entry(zip, "previous-window.json", previous);
            if (inbox != null) entry(zip, "camera-fault-receipts.json", inbox);
        }
        if (bytes.size() > MAX_ZIP) throw new IOException("diagnostic snapshot exceeds limit");
        return bytes.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, Object json) throws IOException {
        ZipEntry item = new ZipEntry(name);
        item.setTime(946684800000L);
        zip.putNextEntry(item);
        zip.write(json.toString().getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    public static void save(Activity owner, Bundle state) {
        byte[] bytes = PENDING.get(owner);
        if (bytes != null) state.putByteArray(STATE, bytes);
        else state.remove(STATE);
    }

    public static void restore(Activity owner, Bundle state) {
        byte[] bytes = state == null ? null : state.getByteArray(STATE);
        if (bytes != null && bytes.length > 0 && bytes.length <= MAX_ZIP) PENDING.put(owner, bytes);
    }

    public static boolean result(Activity owner, int code, int result, Intent reply) {
        if (code != EXPORT) return false;
        byte[] zip = PENDING.remove(owner);
        if (zip == null) return false;
        Uri target = reply == null ? null : reply.getData();
        if (result != Activity.RESULT_OK) return true;
        if (target == null || !"content".equals(target.getScheme())) {
            tell(owner, "未获得有效的目标文档"); return true;
        }
        Context app = owner.getApplicationContext();
        WRITER.execute(() -> write(app, target, zip));
        return true;
    }

    private static void write(Context app, Uri target, byte[] zip) {
        String message;
        boolean written = false;
        try {
            ParcelFileDescriptor descriptor = app.getContentResolver().openFileDescriptor(target, "rw");
            if (descriptor == null) throw new IOException("target unavailable");
            try (OutputStream stream = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor)) {
                if (descriptor.getStatSize() != 0) { report(app, "请选择可验证为空的新文档"); return; }
                stream.write(zip);
            }
            written = true;
            try (InputStream in = app.getContentResolver().openInputStream(target)) {
                if (in == null) throw new IOException("readback unavailable");
                byte[] compare = new byte[zip.length];
                new java.io.DataInputStream(in).readFully(compare);
                if (!Arrays.equals(compare, zip) || in.read() != -1) throw new IOException("readback mismatch");
            }
            message = "诊断 ZIP 已写入并回读";
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("PhoenixDiagnostics", (written ? "zip_readback " : "zip_write ")
                    + e.getClass().getSimpleName());
            message = written ? "诊断 ZIP 已写入，未能核实回读" : "诊断 ZIP 写入失败，请检查所选文档";
        }
        report(app, message);
    }

    private static void report(Context context, String message) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> tell(context, message));
    }
    private static void tell(Context context, String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }
    private int dp(int value) { return Math.round(value * owner.getResources().getDisplayMetrics().density); }
    private LinearLayout column() {
        LinearLayout view = new LinearLayout(owner);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }
    private TextView text(String value) {
        TextView label = new TextView(owner);
        label.setTextColor(PaletteAppearance.PAPER);
        label.setText(value);
        return label;
    }
    private Button button(LinearLayout parent, String label, Runnable click) {
        Button button = new Button(owner);
        button.setText(label);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setTextColor(PaletteAppearance.PAPER);
        button.setBackground(PaletteAppearance.touch(owner, 0xff34473c, 15));
        button.setOnClickListener(v -> click.run());
        parent.addView(button);
        return button;
    }
}
