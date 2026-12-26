package org.phoenixpersonal.gr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;
import org.phoenixpersonal.gr.capture.DocumentExchange;
import org.phoenixpersonal.gr.palette.CameraUiOptions;
import org.phoenixpersonal.gr.palette.CameraDiagnosticsCenter;
import org.phoenixpersonal.gr.palette.LocalGlassHeader;
import org.phoenixpersonal.gr.palette.PhoenixUi;

/** Both entry points present this Activity under the personal Addon's UID. */
public final class CameraSettingsActivity extends Activity {
    private static final Executor IO = Executors.newSingleThreadExecutor();
    private static final String SCROLL_POSITION = "settings-scroll-position";
    private static final String[] LAYOUTS = {"小米沉浸", "分区取景"};
    private static final String[] MOTION = {"仅原厂", "另存副本", "直接保存"};
    private static final String[] RATES = {"系统自动", "60 Hz", "120 Hz"};
    private static final int[][] SWITCH_STATES = {{android.R.attr.state_checked}, {}};
    private boolean dark, applying;
    private TextView grantLabel;
    private int ink, muted, accent, pageColor, cardColor, lineColor, activeFill, ripple;
    private final List<Runnable> bindings = new ArrayList<>();
    private CameraUiOptions options;
    private LinearLayout rows, group;
    private ScrollView scroll;
    private LocalGlassHeader header;
    private DocumentExchange documents;

    @Override protected void onCreate(Bundle state) {
        dark = PhoenixUi.dark(this);
        if (dark) setTheme(android.R.style.Theme_Material_NoActionBar);
        super.onCreate(state);
        org.phoenixpersonal.gr.DiagnosticBuild.register();
        colors();
        documents = new DocumentExchange(this, IO, "ui-options", 345, new DocumentExchange.Data() {
            public String snapshot() throws IOException {
                try { return CameraUiOptions.local(CameraSettingsActivity.this).json().toString(); }
                catch (JSONException e) { throw new IOException(e); }
            }
            public String validate(String json) throws IOException {
                try { return CameraUiOptions.decode(new JSONObject(org.phoenixpersonal.gr.core.ProfileJson.read(json, 4096))).json().toString(); }
                catch (JSONException | IllegalArgumentException e) { throw new IOException(e); }
            }
            public void replace(String checked, String expected) throws IOException {
                synchronized (CameraSettingsActivity.class) {
                    if (!snapshot().equals(expected)) throw new IOException("设置已变更，请重新确认恢复");
                    if (!getSharedPreferences(CameraUiOptions.PREFS, 0).edit().putString(CameraUiOptions.VALUE, checked).commit())
                        throw new IOException("设置未能写入");
                }
                notifyCamera();
            }
        }, this::render);
        documents.restoreState(state);
        CameraDiagnosticsCenter.restore(this, state);
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(pageColor);
        scroll.setClipToPadding(false);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets edge = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            scroll.setPadding(edge.left, edge.top, edge.right, edge.bottom);
            return insets;
        });
        header = new LocalGlassHeader(this, scroll, "相机界面设置");
        setContentView(header);
        int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(dark ? 0 : lightBars, lightBars);
        render();
        if (state != null) scroll.post(() -> scroll.scrollTo(0, state.getInt(SCROLL_POSITION)));
    }

    private void render() {
        try { options = CameraUiOptions.local(this); }
        catch (JSONException | IllegalArgumentException e) { error(e); finish(); return; }
        CameraUiOptions.setDiagnosticsEnabled(options.startupDiagnostics);
        header.setMaterial(options.localGlass, options.trackDepth);
        if (rows == null) buildSettings();
        applying = true;
        try {
            for (Runnable binding : bindings) binding.run();
        } finally {
            applying = false;
        }
    }

    private void buildSettings() {
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(18), dp(20), dp(18), dp(24));
        android.widget.FrameLayout rail = new android.widget.FrameLayout(this) {
            @Override protected void onMeasure(int width, int height) {
                rows.getLayoutParams().width = Math.min(View.MeasureSpec.getSize(width), dp(580));
                super.onMeasure(width, height);
            }
        };
        rail.addView(rows, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        scroll.addView(rail);
        summary();
        section("拍摄界面");
        toggle("启用个人相机界面", "enabled", () -> options.enabled);
        choice("取景布局", "partitioned", LAYOUTS, () -> options.partitioned ? 1 : 0, null);
        choice("风格页快门", "shutter", new String[]{"右侧", "左侧", "中间"}, () -> options.shutterPosition, new int[]{0,1,2});
        choice("交互刷新率", "hz", RATES, this::refreshIndex, new int[]{0,60,120});
        section("光学材质");
        choice("风格界面与设置标题", "local_glass", new String[]{"纯色", "轻透", "局部光学折射"},
                () -> options.localGlass, new int[]{0,1,2});
        choice("强度刻度", "track_material", new String[]{"沿用原设置", "平面", "局部光学折射"},
                () -> options.trackMaterial + 1, new int[]{-1,0,1});
        row("局部折射深度", () -> options.trackDepth + "%", this::pickDepth);
        note(() -> options.localGlass == 2
                ? "色板边缘与触点折射当前风格的色场。设置标题透出下方滚动内容。"
                : "切换至局部光学折射，可查看色板与设置标题的取样效果。");
        section("动效与触觉");
        toggle("原厂控件按压动效", "control_motion", () -> options.controlMotion);
        toggle("模式触觉", "mode_haptics", () -> options.modeHaptics);
        toggle("焦段触觉", "lens_haptics", () -> options.lensHaptics);
        toggle("曝光补偿触觉", "ev_haptics", () -> options.evHaptics);
        toggle("调色板触觉", "pad_haptics", () -> options.padHaptics);
        section("照片");
        toggle("另存个人 SDR JPEG 副本", "save_copy", () -> options.saveCopy);
        View quality = choice("副本调色画质", "copy_quality", new String[]{"快速", "均衡", "极致"},
                () -> options.copyQuality, new int[]{0,1,2});
        bindings.add(() -> quality.setVisibility(options.saveCopy ? View.VISIBLE : View.GONE));
        note(() -> "普通照片保留原片，副本适用于支持的 SDR JPEG。");
        section("实况照片");
        choice("实况保存方式", "motion_output", MOTION,
                () -> options.motionOutput, new int[]{0,1,2});
        note(() -> options.motionOutput == CameraUiOptions.MOTION_DIRECT
                ? "只保存一张调色实况，不另留未调色原片。封面和短片都会重新编码，无法撤销。处理失败或格式不支持时仅保存原厂实况。"
                : options.motionOutput == CameraUiOptions.MOTION_COPY
                ? "保留原厂实况，另存一张封面和短片同色的实况。"
                : "只保存原厂实况。摄影风格仅在取景时显示。");
        toggle("实况短片轻防抖", "steady_motion", () -> options.steadyMotion);
        note(() -> "锁屏相机从原图开始。选择「直接保存」后，可用内置风格拍摄 SDR 实况，其余方式锁屏时仅预览。轻防抖会略裁短片四边。");
        section("诊断与权限");
        toggle("本轮诊断日志", "startup_diagnostics", () -> options.startupDiagnostics);
        action("诊断中心", () -> CameraDiagnosticsCenter.open(this, new CameraDiagnosticsCenter.FaultInbox() {
            public boolean enabled() { return CameraFaultInbox.isEnabled(CameraSettingsActivity.this); }
            public void setEnabled(boolean enabled) { CameraFaultInbox.setEnabled(CameraSettingsActivity.this, enabled); }
            public org.json.JSONArray snapshot() { return CameraFaultInbox.snapshot(CameraSettingsActivity.this); }
        }));
        grantLabel = addNote();
        action("重新授权相机读取界面设置", () -> {
            try {
                CameraUiOptions.shareWithCamera(this);
                notifyCamera();
                refreshGrantStatus();
            } catch (SecurityException | IllegalArgumentException denied) {
                Toast.makeText(this, "系统未能授予相机读取权限", Toast.LENGTH_LONG).show();
            }
        });
        section("列表与备份");
        choice("列表样式", "grouped", new String[]{"简洁列表", "分组卡片"}, () -> options.grouped ? 1 : 0, null);
        action("备份界面设置", () -> documents.choose(false));
        action("从备份恢复界面设置", () -> documents.choose(true));
        note(() -> "配方和镜头草稿可在专业调色的「配方」中单独备份。");
    }

    private void pickDepth() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), dp(12), dp(24), dp(8));
        TextView value = label(options.trackDepth + "%", 26);
        value.setTag("glass-depth-value");
        value.setGravity(Gravity.CENTER);
        value.setTextColor(accent);
        content.addView(value);
        android.widget.SeekBar depth = new android.widget.SeekBar(this);
        depth.setTag("glass-depth-slider");
        depth.setMax(100);
        depth.setProgress(options.trackDepth);
        depth.setContentDescription("局部折射深度");
        depth.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar bar, int progress, boolean user) {
                text(value, progress + "%");
            }
            public void onStartTrackingTouch(android.widget.SeekBar bar) {}
            public void onStopTrackingTouch(android.widget.SeekBar bar) {}
        });
        content.addView(depth, new LinearLayout.LayoutParams(-1, dp(48)));
        new AlertDialog.Builder(this).setTitle("局部折射深度").setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("保存", (dialog, button) -> change("track_depth", depth.getProgress())).show();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshGrantStatus();
    }

    private void refreshGrantStatus() {
        if (grantLabel != null) text(grantLabel, cameraGrantStatus());
    }

    private String cameraGrantStatus() {
        try {
            int uid = getPackageManager().getApplicationInfo("com.android.camera", 0).uid;
            boolean granted = checkUriPermission(CameraUiOptions.URI, -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    == PackageManager.PERMISSION_GRANTED;
            return granted ? "相机已获设置读取权限。返回相机时会读取最新设置。"
                    : "相机当前没有界面设置读取权限。重新授权后返回相机。";
        } catch (PackageManager.NameNotFoundException missing) {
            return "系统未找到可授权的小米相机。";
        }
    }

    private void summary() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, 0, 0, dp(12));
        TextView title = label("相机设置", 26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setAccessibilityHeading(true);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView done = label("完成", 15);
        done.setTextColor(accent);
        done.setGravity(Gravity.CENTER);
        done.setMinHeight(dp(48));
        done.setMinWidth(dp(62));
        done.setPadding(dp(10), 0, dp(10), 0);
        done.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), surface(activeFill, 24, 0), null));
        done.setOnClickListener(v -> finish());
        bar.addView(done);
        rows.addView(bar);

        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(19), dp(17), dp(16), dp(17));
        card.setBackground(surface(0xff12342f, 24, 0));
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        card.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        TextView brand = label("PHOENIX GR", 11);
        brand.setLetterSpacing(.16f);
        brand.setTextColor(0xffa9dcc8);
        info.addView(brand);
        TextView primary = label("", 19);
        primary.setTypeface(Typeface.DEFAULT_BOLD);
        primary.setTextColor(Color.WHITE);
        primary.setPadding(0, dp(6), 0, dp(3));
        info.addView(primary);
        TextView detail = label("", 13);
        detail.setTextColor(0xffddf2e8);
        info.addView(detail);
        View lens = new View(this) {
            private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                canvas.translate(getWidth() * .5f, getHeight() * .5f);
                canvas.scale(getWidth() / 72f, getHeight() / 72f);
                pen.setStyle(Paint.Style.STROKE);
                pen.setStrokeWidth(1.5f);
                pen.setColor(0xff689d8b);
                canvas.drawCircle(0, 0, 32, pen);
                for (int i = 0; i < 8; i++) {
                    pen.setColor(0xffcbeee1);
                    canvas.drawLine(-5, -12, 21, -12, pen);
                    canvas.drawLine(21, -12, 24, -4, pen);
                    canvas.rotate(45);
                }
                pen.setStyle(Paint.Style.FILL);
                pen.setColor(0xff84cfaf);
                canvas.drawCircle(0, 0, 6, pen);
            }
        };
        lens.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(lens, new LinearLayout.LayoutParams(dp(70), dp(70)));
        bindings.add(() -> {
            text(primary, options.enabled ? LAYOUTS[options.partitioned ? 1 : 0] + "  ·  " + RATES[refreshIndex()] : "个人界面已停用");
            text(detail, "实况 " + MOTION[options.motionOutput] +
                    (options.motionOutput != 0 && options.steadyMotion ? "   ·   轻防抖" : ""));
        });
        rows.addView(card);
        LinearLayout jumps = new LinearLayout(this);
        jumps.setPadding(0, dp(12), 0, 0);
        jumps.setBaselineAligned(false);
        jump(jumps, "实况", "实况照片");
        jump(jumps, "材质", "光学材质");
        jump(jumps, "触觉", "动效与触觉");
        jump(jumps, "诊断", "诊断与权限");
        rows.addView(jumps);
    }

    private void jump(LinearLayout rail, String title, String section) {
        TextView button = label(title, 14);
        button.setMinHeight(dp(48));
        button.setGravity(Gravity.CENTER);
        button.setTextColor(accent);
        button.setContentDescription("前往" + section);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), surface(cardColor, 18, lineColor), null));
        button.setOnClickListener(v -> {
            View target = rows.findViewWithTag(section);
            scroll.scrollTo(0, target.getTop() - dp(52));
            target.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
        });
        LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1);
        if (rail.getChildCount() > 0) cell.setMarginStart(dp(6));
        rail.addView(button, cell);
    }

    private int refreshIndex() { return options.refreshRate == 0 ? 0 : options.refreshRate == 60 ? 1 : 2; }

    private void section(String name) {
        TextView heading = label(name, 14);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setTextColor(accent);
        heading.setAccessibilityHeading(true);
        heading.setTag(name);
        heading.setPadding(dp(9), dp(20), 0, dp(8));
        rows.addView(heading);
        group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setClipToOutline(true);
        GradientDrawable divider = new GradientDrawable();
        divider.setColor(lineColor);
        divider.setSize(1, 1);
        group.setDividerDrawable(divider);
        group.setDividerPadding(dp(16));
        group.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        LinearLayout section = group;
        bindings.add(() -> {
            if (!Boolean.valueOf(options.grouped).equals(section.getTag())) {
                section.setTag(options.grouped);
                section.setBackground(options.grouped ? surface(cardColor, 22, lineColor) : surface(cardColor, 10, 0));
            }
        });
        rows.addView(group);
    }

    private void toggle(String text, String key, BooleanSupplier selected) {
        Switch control = new Switch(this);
        styleRow(control);
        control.setTag(key);
        control.setText(text);
        control.setSwitchPadding(dp(12));
        control.setTrackTintList(new ColorStateList(SWITCH_STATES,
                dark ? new int[]{0xff7bbca2, 0xff62756b} : new int[]{0xff36765d, 0xff8b9d92}));
        control.setThumbTintList(ColorStateList.valueOf(dark ? 0xfff2f8f4 : Color.WHITE));
        bindings.add(() -> control.setChecked(selected.getAsBoolean()));
        control.setOnCheckedChangeListener((button, value) -> { if (!applying) change(key, value); });
        group.addView(control);
    }

    private View choice(String name, String key, String[] values, IntSupplier selected, int[] codes) {
        Button button = row(name, () -> values[selected.getAsInt()], () -> new AlertDialog.Builder(this).setTitle(name)
                .setSingleChoiceItems(values, selected.getAsInt(), (dialog, index) -> {
                    dialog.dismiss();
                    change(key, codes == null ? (Object)(index == 1) : codes[index]);
                }).setNegativeButton(android.R.string.cancel, null).show());
        button.setTag(key);
        return button;
    }

    private void change(String key, Object value) {
        try {
            synchronized (CameraSettingsActivity.class) {
                JSONObject update = CameraUiOptions.local(this).json().put(key, value);
                CameraUiOptions.decode(update);
                getSharedPreferences(CameraUiOptions.PREFS, 0).edit().putString(CameraUiOptions.VALUE, update.toString()).apply();
            }
            notifyCamera();
            render();
        } catch (JSONException | IllegalArgumentException e) { error(e); }
    }

    private void notifyCamera() {
        getContentResolver().notifyChange(CameraUiOptions.URI, null, 0);
    }

    private void note(Supplier<String> message) {
        TextView label = addNote();
        bindings.add(() -> text(label, message.get()));
    }

    private TextView addNote() {
        TextView label = label("", 13);
        label.setTextColor(muted);
        label.setPadding(dp(16), dp(9), dp(16), dp(13));
        group.addView(label);
        return label;
    }

    private GradientDrawable surface(int fill, int radius, int stroke) {
        GradientDrawable face = new GradientDrawable();
        face.setColor(fill);
        face.setCornerRadius(dp(radius));
        face.setStroke(dp(1), stroke);
        return face;
    }

    private void action(String text, Runnable click) {
        row(text, null, click);
    }

    private Button row(String title, Supplier<String> detail, Runnable click) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        styleRow(button);
        button.setAllCaps(false);
        button.setText(title);
        Drawable next = new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override public void draw(Canvas canvas) {
                float x = getBounds().exactCenterX(), y = getBounds().exactCenterY();
                float dx = getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? -dp(2) : dp(2);
                paint.setColor(muted);
                paint.setStrokeWidth(getResources().getDisplayMetrics().density * 1.6f);
                paint.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawLine(x - dx, y - dp(4), x + dx, y, paint);
                canvas.drawLine(x + dx, y, x - dx, y + dp(4), paint);
            }
            @Override public void setAlpha(int value) {}
            @Override public void setColorFilter(ColorFilter value) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
        next.setBounds(0, 0, dp(10), dp(14));
        button.setCompoundDrawablesRelative(null, null, next, null);
        button.setCompoundDrawablePadding(dp(10));
        button.setOnClickListener(v -> click.run());
        if (detail != null) bindings.add(() -> {
            String value = title + "\n" + detail.get();
            if (value.contentEquals(button.getText())) return;
            android.text.SpannableString content = new android.text.SpannableString(value);
            int start = title.length() + 1;
            content.setSpan(new android.text.style.ForegroundColorSpan(muted), start, value.length(), 0);
            content.setSpan(new android.text.style.RelativeSizeSpan(.83f), start, value.length(), 0);
            button.setText(content);
        });
        group.addView(button);
        return button;
    }

    private void styleRow(TextView view) {
        view.setTextColor(ink);
        view.setTextSize(16);
        view.setTypeface(Typeface.DEFAULT);
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        view.setMinHeight(dp(52));
        view.setPaddingRelative(dp(16), dp(10), dp(16), dp(10));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), null,
                new android.graphics.drawable.ColorDrawable(Color.WHITE)));
    }

    private void colors() {
        PhoenixUi.Colors colors = PhoenixUi.colors(this);
        ink = colors.ink;
        muted = colors.secondary;
        accent = colors.accent;
        pageColor = colors.page;
        cardColor = colors.surface;
        lineColor = colors.line;
        activeFill = colors.selection;
        ripple = colors.ripple;
    }

    private static void text(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private int dp(int n) { return Math.round(getResources().getDisplayMetrics().density * n); }
    private TextView label(String text, int size) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(ink);
        return label;
    }
    private void error(Exception e) { Toast.makeText(this, e.toString(), Toast.LENGTH_LONG).show(); }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt(SCROLL_POSITION, scroll.getScrollY());
        documents.saveState(state);
        CameraDiagnosticsCenter.save(this, state);
    }

    @Override protected void onPause() {
        CameraDiagnosticsCenter.close(this);
        super.onPause();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        if (!CameraDiagnosticsCenter.result(this, code, result, data)
                && !documents.result(code, result, data)) super.onActivityResult(code, result, data);
    }
}
