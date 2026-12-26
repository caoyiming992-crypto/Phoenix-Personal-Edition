package org.phoenixpersonal.gr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.phoenixpersonal.gr.core.Profile;

/** Shared by the optional add-on and the in-camera entry. */
public final class GrActivity extends Activity {
    private static final int PICK_PHOTO = 2101;
    private static final int SAVE_PHOTO = 2102;
    private static final int PICK_PROFILE = 2103;
    private static final int SAVE_PROFILE = 2104;
    private static final String[] STYLE_IDS = {null, "gr3-pos", "gr3-neg", "gr4-pos", "gr4-neg", "gr4-cine-y", "gr4-cine-g"};
    private static final String[] STYLE_LABELS = {"", "GR3 Pos", "GR3 Neg", "GR4 Pos", "GR4 Neg", "GR4 Cine Y", "GR4 Cine G"};
    private static final int[] STYLE_PERCENT = {100, 85, 90, 85, 90, 75, 75};
    private static final String[] PRESETS = {"soft", "standard", "rich"};
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(job -> new Thread(job, "PE02 photo documents"));
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean ACTIVE_JOB = new AtomicBoolean();

    private interface Job { Object run() throws IOException; }

    private static final class Result {
        final int kind;
        final Object value;
        final Throwable failure;

        Result(int kind, Object value, Throwable failure) {
            this.kind = kind;
            this.value = value;
            this.failure = failure;
        }
    }

    private static final class Session {
        GrActivity view;
        GrPhotoExport.Prepared prepared;
        Uri source;
        Profile jobProfile;
        Result result;
        int pending;
        boolean running;
        boolean abandoned;
        String status = "";

        void cleanPhoto() {
            if (prepared != null) prepared.file.delete();
            prepared = null;
            source = null;
        }

        void dispatch() {
            if (result == null) return;
            if (abandoned) {
                if (result.value instanceof GrPhotoExport.Prepared) ((GrPhotoExport.Prepared) result.value).file.delete();
                cleanPhoto();
                result = null;
            } else if (view != null) {
                Result complete = result;
                result = null;
                view.onJobResult(complete);
            }
        }
    }

    private Session session;
    private GrSettings store;
    private GrSettings.Snapshot settings = new GrSettings.Snapshot(Profile.defaults(), null);
    private boolean chinese;
    private boolean storeReadable;
    private RadioGroup modes;
    private RadioButton stock;
    private RadioButton gr;
    private Switch cinema;
    private Button style;
    private TextView lutValue;
    private SeekBar lutStrength;
    private Switch hdf;
    private Button preset;
    private TextView hdfValue;
    private SeekBar hdfStrength;
    private Button photo;
    private Button backup;
    private Button restore;
    private Button undo;
    private TextView status;

    @Override protected void onCreate(Bundle state) {
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        setTheme(night ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        Configuration configuration = getResources().getConfiguration();
        chinese = (Build.VERSION.SDK_INT >= 24 ? configuration.getLocales().get(0) : configuration.locale)
            .getLanguage().equals("zh");
        Object retained = getLastNonConfigurationInstance();
        session = retained instanceof Session ? (Session) retained : readSession(state);
        session.view = this;
        store = new GrSettings(new File(getFilesDir(), "phoenix-pe02-gr-profile"));
        buildUi();
        readSettings();
        refresh();
        session.dispatch();
    }

    private Session readSession(Bundle state) {
        Session restored = new Session();
        if (state == null) return restored;
        restored.pending = state.getInt("pending");
        String source = state.getString("source");
        if (source != null) restored.source = Uri.parse(source);
        restored.prepared = GrPhotoExport.staged(this, state.getString("prepared"), state.getBoolean("rendered"));
        String profile = state.getString("snapshot");
        if (profile != null) restored.jobProfile = Profile.parse(profile);
        if (state.getBoolean("running")) {
            restored.status = say("操作已中断，请重新尝试。", "The operation was interrupted. Try again.");
            restored.cleanPhoto();
        }
        return restored;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("pending", session.pending);
        state.putBoolean("running", session.running);
        if (session.source != null) state.putString("source", session.source.toString());
        if (session.jobProfile != null) state.putString("snapshot", session.jobProfile.encode());
        if (session.prepared != null) {
            state.putString("prepared", session.prepared.file.getName());
            state.putBoolean("rendered", session.prepared.rendered);
        }
    }

    @Override public Object onRetainNonConfigurationInstance() { return session; }

    @Override protected void onResume() {
        super.onResume();
        if (!session.running && session.pending == 0) {
            readSettings();
            refresh();
        }
    }

    @Override protected void onDestroy() {
        if (session.view == this) {
            session.view = null;
            if (isFinishing()) {
                session.abandoned = true;
                if (!session.running) session.cleanPhoto();
            }
        }
        super.onDestroy();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        if (Build.VERSION.SDK_INT >= 30) scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets areas = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(areas.left, areas.top, areas.right, areas.bottom);
            return insets;
        });
        else scroll.setFitsSystemWindows(true);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(20), dp(20), dp(20), dp(24));
        scroll.addView(column);
        setContentView(scroll);

        line(column, say("GR 照片处理", "GR photo processing"), 27, 0);
        line(column, say("普通 SDR JPEG 成片 · 无实时取景", "Standard SDR JPEG photos · No live view"), 14, 6);

        modes = new RadioGroup(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        stock = mode(say("原厂", "Stock"));
        gr = mode("GR");
        modes.addView(stock);
        modes.addView(gr);
        column.addView(modes);
        stock.setOnClickListener(view -> setMode(false));
        gr.setOnClickListener(view -> setMode(true));

        cinema = toggle(column, say("显示 Cinema 风格", "Show Cinema looks"));
        cinema.setOnClickListener(view -> {
            Profile p = settings.current;
            update(p.withPhoto(p.gr, cinema.isChecked(), p.lut, p.lutPercent, p.hdf, p.hdfPercent, p.preset));
        });
        style = button(column, "", this::chooseStyle);
        lutValue = line(column, "", 15, 6);
        lutStrength = slider(column, say("色彩强度", "Color strength"), false);

        hdf = toggle(column, say("HDF 高光扩散", "HDF highlight diffusion"));
        hdf.setOnClickListener(view -> {
            Profile p = settings.current;
            update(p.withPhoto(p.gr, p.cinema, p.lut, p.lutPercent, hdf.isChecked(), p.hdfPercent, p.preset));
        });
        preset = button(column, "", this::choosePreset);
        hdfValue = line(column, "", 15, 6);
        hdfStrength = slider(column, say("HDF 强度", "HDF strength"), true);

        photo = button(column, "", this::pickPhoto);
        status = line(column, "", 14, 6);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        line(column, say("配方备份", "Recipe backup"), 19, 18);
        backup = button(column, say("导出配方", "Export recipe"), this::saveProfile);
        restore = button(column, say("导入并恢复配方", "Import and restore recipe"), this::pickProfile);
        undo = button(column, say("撤销上次恢复", "Undo last restore"), this::undoProfile);
    }

    private RadioButton mode(String title) {
        RadioButton button = new RadioButton(this);
        button.setId(View.generateViewId());
        button.setText(title);
        button.setMinHeight(dp(48));
        return button;
    }

    private Switch toggle(LinearLayout column, String title) {
        Switch toggle = new Switch(this);
        toggle.setText(title);
        toggle.setMinHeight(dp(48));
        column.addView(toggle, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        return toggle;
    }

    private Button button(LinearLayout column, String title, Runnable onClick) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setText(title);
        button.setOnClickListener(view -> onClick.run());
        column.addView(button, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        return button;
    }

    private TextView line(LinearLayout column, String title, int size, int margin) {
        TextView label = new TextView(this);
        label.setTextSize(size);
        label.setText(title);
        LinearLayout.LayoutParams sizeAndMargin = new LinearLayout.LayoutParams(-1, -2);
        sizeAndMargin.topMargin = dp(margin);
        column.addView(label, sizeAndMargin);
        return label;
    }

    private SeekBar slider(LinearLayout column, String title, boolean isHdf) {
        SeekBar seek = new SeekBar(this);
        seek.setContentDescription(title);
        seek.setMax(100);
        seek.setMinHeight(dp(48));
        seek.setKeyProgressIncrement(5);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;

            @Override public void onProgressChanged(SeekBar bar, int percent, boolean fromUser) {
                if (!fromUser) return;
                updateStrengthLabel(isHdf, percent);
                if (!dragging) setStrength(isHdf, percent);
            }

            @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }

            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                setStrength(isHdf, bar.getProgress());
            }
        });
        column.addView(seek);
        return seek;
    }

    private void refresh() {
        Profile p = settings.current;
        boolean idle = !session.running && session.pending == 0;
        boolean active = idle && storeReadable;
        boolean grControls = active && p.gr;
        int choice = visibleStyle(p);
        modes.check(p.gr ? gr.getId() : stock.getId());
        stock.setEnabled(active);
        gr.setEnabled(active);
        cinema.setChecked(p.cinema);
        cinema.setEnabled(grControls);
        style.setEnabled(grControls);
        style.setText(say("色彩风格 · ", "Color look · ") + styleNames(p.cinema)[choice]);
        lutStrength.setEnabled(grControls && choice != 0);
        lutStrength.setProgress(p.lutPercent);
        updateStrengthLabel(false, p.lutPercent);
        hdf.setChecked(p.hdf);
        hdf.setEnabled(grControls);
        int presetIndex = p.preset.equals("soft") ? 0 : p.preset.equals("standard") ? 1 : 2;
        preset.setEnabled(grControls && p.hdf);
        preset.setText("HDF · " + presetNames()[presetIndex]);
        hdfStrength.setEnabled(grControls && p.hdf);
        hdfStrength.setProgress(p.hdfPercent);
        updateStrengthLabel(true, p.hdfPercent);
        photo.setEnabled(idle);
        photo.setText(hasEffects(p) ? say("选择 SDR JPEG 并另存", "Select SDR JPEG and export")
                : say("选择 JPEG 并另存原样副本", "Select JPEG and save original copy"));
        backup.setEnabled(active);
        restore.setEnabled(active);
        undo.setEnabled(active && settings.beforeRestore != null);
        status.setText(session.status);
    }

    private void updateStrengthLabel(boolean isHdf, int percent) {
        TextView value = isHdf ? hdfValue : lutValue;
        value.setText((isHdf ? say("HDF 强度 ", "HDF strength ") : say("色彩强度 ", "Color strength ")) + percent + "%");
    }

    private String[] styleNames(boolean optional) {
        String[] labels = new String[optional ? STYLE_LABELS.length : 5];
        System.arraycopy(STYLE_LABELS, 0, labels, 0, labels.length);
        labels[0] = say("无", "None");
        return labels;
    }

    private String[] presetNames() {
        return chinese ? new String[] {"轻柔", "标准", "浓郁"} : new String[] {"Soft", "Standard", "Rich"};
    }

    private static int visibleStyle(Profile p) {
        int count = p.cinema ? STYLE_IDS.length : 5;
        for (int at = 1; at < count; at++) if (STYLE_IDS[at].equals(p.lut)) return at;
        return 0;
    }

    private void chooseStyle() {
        Profile p = settings.current;
        new AlertDialog.Builder(this).setTitle(say("色彩风格", "Color look"))
            .setSingleChoiceItems(styleNames(p.cinema), visibleStyle(p), (dialog, choice) -> {
                dialog.dismiss();
                if (choice == visibleStyle(p) && (choice != 0 || p.lut == null)) return;
                update(p.withPhoto(p.gr, p.cinema, STYLE_IDS[choice], STYLE_PERCENT[choice], p.hdf, p.hdfPercent, p.preset));
            }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void choosePreset() {
        Profile p = settings.current;
        new AlertDialog.Builder(this).setTitle(say("HDF 档位", "HDF preset"))
            .setItems(presetNames(), (dialog, choice) ->
                update(p.withPhoto(p.gr, p.cinema, p.lut, p.lutPercent, p.hdf, p.hdfPercent, PRESETS[choice])))
            .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void setMode(boolean selected) {
        Profile p = settings.current;
        update(p.withPhoto(selected, p.cinema, p.lut, p.lutPercent, p.hdf, p.hdfPercent, p.preset));
    }

    private void setStrength(boolean isHdf, int strength) {
        Profile p = settings.current;
        update(p.withPhoto(p.gr, p.cinema, p.lut, isHdf ? p.lutPercent : strength, p.hdf,
                isHdf ? strength : p.hdfPercent, p.preset));
    }

    private void readSettings() {
        if (Build.VERSION.SDK_INT < 26) {
            session.status = say("此 Android 版本只支持另存原样副本。", "This Android version supports original copies only.");
            return;
        }
        try {
            settings = store.load();
            storeReadable = true;
        } catch (IOException | RuntimeException failure) {
            settings = new GrSettings.Snapshot(Profile.defaults(), null);
            storeReadable = false;
            session.status = say("配置无法读取，当前仅可另存原样副本。", "Settings could not be read. Only an original copy is available.");
        }
    }

    private void update(Profile next) {
        try {
            settings = store.update(settings.current, next, false);
            session.status = "";
        } catch (IOException | RuntimeException invalid) {
            readSettings();
            session.status = say("配置未保存。已重新读取当前配置。", "Settings could not be saved. The current settings were reloaded.");
        }
        refresh();
    }

    private void undoProfile() {
        try {
            settings = store.undoRestore(settings.current);
            session.status = say("已恢复到导入前的配方。", "Restored the recipe used before the import.");
        } catch (IOException | RuntimeException failure) {
            readSettings();
            session.status = say("无法撤销。配方可能已修改。", "Could not undo the restore. The recipe may have changed.");
        }
        refresh();
    }

    private void pickPhoto() {
        Profile profile = settings.current;
        if (!hasEffects(profile)) {
            open(PICK_PHOTO, "image/jpeg", profile);
            return;
        }
        new AlertDialog.Builder(this).setTitle(say("确认照片类型", "Confirm the photo type"))
            .setMessage(say("请选择普通 SDR sRGB JPEG。若已使用原厂黑柔或白柔，请关闭本工具的 HDF 后再选。",
                "Choose a standard SDR sRGB JPEG. If the camera used black or white soft focus, turn off HDF here before selecting it."))
            .setPositiveButton(say("选择符合要求的照片", "Choose compatible photo"),
                (dialog, which) -> open(PICK_PHOTO, "image/jpeg", profile))
            .setNegativeButton(android.R.string.cancel, null).show();
    }

    private static boolean hasEffects(Profile p) { return p.applicableLut() != null || p.appliesHdf(); }

    private void pickProfile() { open(PICK_PROFILE, "*/*", settings.current); }

    private void saveProfile() {
        session.jobProfile = settings.current;
        create(SAVE_PROFILE, "application/json", "Phoenix-GR-recipe.json");
    }

    private void open(int request, String mime, Profile snapshot) {
        session.jobProfile = snapshot;
        picker(request, new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }

    private void create(int request, String mime, String title) {
        picker(request, new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime)
            .putExtra(Intent.EXTRA_TITLE, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
    }

    private void picker(int request, Intent intent) {
        session.pending = request;
        refresh();
        try {
            startActivityForResult(intent.addCategory(Intent.CATEGORY_OPENABLE), request);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            session.pending = 0;
            session.cleanPhoto();
            session.status = say("系统文件选择器不可用。", "The system document picker is unavailable.");
            refresh();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != session.pending) return;
        session.pending = 0;
        Uri uri = data == null ? null : data.getData();
        if (result != RESULT_OK || !GrPhotoExport.isContent(uri)) {
            session.cleanPhoto();
            session.status = say("已取消。", "Canceled.");
            refresh();
            return;
        }
        Context app = getApplicationContext();
        Profile profile = session.jobProfile;
        switch (request) {
            case PICK_PHOTO:
                session.source = uri;
                if (profile != null && submit(request, () -> GrPhotoExport.prepare(app, uri, profile))) return;
                break;
            case SAVE_PHOTO:
                GrPhotoExport.Prepared prepared = session.prepared;
                Uri original = session.source;
                if (prepared != null && original != null && submit(request, () -> {
                    GrPhotoExport.writePhoto(app, original, uri, prepared);
                    return prepared.rendered;
                })) return;
                if (prepared == null) session.status = say("临时成片已失效，请重新选择原片。", "The temporary copy expired. Select the original again.");
                break;
            case PICK_PROFILE:
                if (profile != null && submit(request, () -> GrPhotoExport.readProfile(app, uri))) return;
                break;
            case SAVE_PROFILE:
                if (profile != null && submit(request, () -> {
                    GrPhotoExport.writeProfile(app, uri, profile);
                    return null;
                })) return;
                break;
            default: break;
        }
        session.cleanPhoto();
        refresh();
    }

    private boolean submit(int request, Job job) {
        if (!ACTIVE_JOB.compareAndSet(false, true)) {
            session.status = say("另一项处理正在进行，请稍后再试。", "Another document operation is running. Try again shortly.");
            return false;
        }
        session.running = true;
        session.status = say("处理中…", "Working…");
        refresh();
        Session work = session;
        WORKER.execute(() -> {
            Object value = null;
            Throwable failure = null;
            try {
                value = job.run();
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                failure = error;
            }
            Result done = new Result(request, value, failure);
            MAIN.post(() -> {
                ACTIVE_JOB.set(false);
                work.running = false;
                work.result = done;
                work.dispatch();
            });
        });
        return true;
    }

    private void onJobResult(Result result) {
        if (result.failure != null) {
            session.cleanPhoto();
            session.status = failure(result.kind, result.failure);
            refresh();
            return;
        }
        switch (result.kind) {
            case PICK_PHOTO:
                session.prepared = (GrPhotoExport.Prepared) result.value;
                session.status = say("请选择新照片的保存位置。", "Choose where to save the new photo.");
                create(SAVE_PHOTO, "image/jpeg", session.prepared.rendered ? "Phoenix-GR.jpg" : "Photo-original-copy.jpg");
                return;
            case SAVE_PHOTO:
                session.cleanPhoto();
                session.status = Boolean.TRUE.equals(result.value)
                    ? say("已另存为新 JPEG。", "Saved as a new JPEG.")
                    : say("已另存原样副本，照片字节保持一致。", "Saved an original copy with identical photo bytes.");
                break;
            case PICK_PROFILE:
                try {
                    settings = store.update(session.jobProfile, (Profile) result.value, true);
                    session.status = say("已恢复配方。修改前可撤销本次恢复。", "Recipe restored. You can undo this restore before making further edits.");
                } catch (IOException | RuntimeException failure) {
                    readSettings();
                    session.status = say("配方未恢复。请核对当前设置后重试。", "Could not restore the recipe. Review the current settings and try again.");
                }
                break;
            case SAVE_PROFILE:
                session.status = say("已导出配方。", "Recipe exported.");
                break;
            default: break;
        }
        session.jobProfile = null;
        refresh();
    }

    private String failure(int request, Throwable error) {
        if (error instanceof JpegSdr.Unsupported) {
            return say("此文件不符合普通 SDR sRGB JPEG 处理条件。可在原厂模式另存原样副本。",
                       "This file is outside the standard SDR sRGB JPEG processing contract. Stock mode can save an original copy.");
        }
        if (error instanceof GrPhotoExport.Capacity || error instanceof OutOfMemoryError) {
            return say("照片超出可用处理预算，原片未修改。", "The photo exceeds the processing budget. The source was left intact.");
        }
        if (error instanceof GrPhotoExport.WriteFailure && ((GrPhotoExport.WriteFailure) error).mayHavePartial) {
            return say("保存失败。输出位置可能留下不完整文件。", "Save failed. An incomplete file may remain at the destination.");
        }
        if (request == PICK_PROFILE) {
            return say("无法读取有效的配方，当前配置未更改。", "Could not read a valid recipe. The current settings were kept.");
        }
        return say("文件操作失败。请检查文件和保存位置。", "The file operation failed. Check the file and destination.");
    }

    private int dp(float size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private String say(String zh, String en) { return chinese ? zh : en; }
}
