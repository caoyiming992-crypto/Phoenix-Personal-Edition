package org.phoenixpersonal.gr.xposed;

import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import de.robv.android.xposed.XposedBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.phoenixpersonal.gr.addon.CubePack;
import org.phoenixpersonal.gr.core.Profile;
import org.phoenixpersonal.gr.nativecapture.CaptureStyle;
import org.phoenixpersonal.gr.xposed.FrozenPhotoPorts.Selection;

/** Shortcut to authenticated styles in the native filter panel, on explicit user action. */
final class NativePhotoPanel {
    private static final String CONTROL = "org.phoenixpersonal.gr.pe02r1.capture";
    private static final ExecutorService IMPORT_READ = Executors.newSingleThreadExecutor();
    private final FrozenPhotoPorts ports;
    private final ImportedStyles styles;
    private Selection prior;
    private String lastApplied;
    private long actionGeneration;
    private boolean enabled = true;
    private final java.util.WeakHashMap<View, java.lang.ref.WeakReference<Object>> roots = new java.util.WeakHashMap<>();

    void setEnabled(boolean value) {
        if (enabled == value) return;
        enabled = value;
        actionGeneration++;
        for (View root : new ArrayList<>(roots.keySet())) {
            if (root == null) continue;
            View control = root.findViewWithTag(CONTROL);
            if (!value && control != null && control.getParent() instanceof FrameLayout) {
                ((FrameLayout)control.getParent()).removeView(control);
            } else if (value && root.isAttachedToWindow()) {
                Object fragment = roots.get(root).get();
                if (fragment != null) attach(fragment, root);
            }
        }
    }

    NativePhotoPanel(FrozenPhotoPorts ports) {
        this.ports = ports;
        styles = new ImportedStyles(ports);
    }

    void attach(Object fragment, View root) {
        roots.put(root, new java.lang.ref.WeakReference<>(fragment));
        if (!enabled) return;
        try {
            if (!ports.photo(fragment)) return;
            Context context = root.getContext();
            int id = context.getResources().getIdentifier("filter_cv_frame_layout", "id", CameraLoadEntry.CAMERA);
            View nativeArea = root.findViewById(id);
            if (!(nativeArea instanceof FrameLayout) || nativeArea.findViewWithTag(CONTROL) != null) return;

            FrameLayout frame = (FrameLayout) nativeArea;
            Button open = new Button(context, null, android.R.attr.borderlessButtonStyle);
            open.setText("GR");
            open.setContentDescription("GR 拍摄配置");
            open.setTag(CONTROL);
            int size = Math.round(48 * context.getResources().getDisplayMetrics().density);
            open.setMinimumWidth(size);
            FrameLayout.LayoutParams anchor = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
            frame.addView(open, anchor);
            open.setOnClickListener(view -> list(fragment, root, open));
        } catch (ReflectiveOperationException failure) {
            XposedBridge.log(failure);
        }
    }

    private void list(Object fragment, View root, Button open) {
        final List<String> values;
        try {
            if (!active(fragment, root)) return;
            values = ports.visibleValues(fragment);
        } catch (ReflectiveOperationException failure) {
            fail(root, failure);
            return;
        }
        long request = ++actionGeneration;
        open.setEnabled(false);
        Context context = root.getContext();
        IMPORT_READ.execute(() -> {
            try {
                Map<CubePack, String> verified = styles.verified(context, values);
                root.post(() -> {
                    open.setEnabled(true);
                    if (request == actionGeneration && root.isShown()) show(fragment, root, verified);
                });
            } catch (ReflectiveOperationException failure) {
                root.post(() -> {
                    open.setEnabled(true);
                    fail(root, failure);
                });
            }
        });
    }

    private void show(Object fragment, View root, Map<CubePack, String> verified) {
        try {
            if (!active(fragment, root)) return;
            Context context = root.getContext();
            if (verified.isEmpty()) {
                new AlertDialog.Builder(context).setTitle("GR 拍摄配置")
                        .setMessage("没有已通过核对的 GR 滤镜。请在高级设置的「自定义 LUT」中，从空槽导入 Phoenix GR 保存的 .cube。")
                        .setPositiveButton("确定", null).show();
                return;
            }
            Selection current = ports.current(fragment);
            if (current == null) return;
            if (!current.value.equals(lastApplied)) {
                prior = null;
                lastApplied = null;
            }
            String activeVerified = verified.containsValue(current.value) ? current.value : null;
            List<CubePack> options = new ArrayList<>(verified.keySet());
            String[] labels = new String[options.size()];
            for (int i = 0; i < options.size(); i++) labels[i] = options.get(i).style().label();
            new AlertDialog.Builder(context).setTitle("GR 拍摄配置")
                    .setItems(labels, (dialog, index) -> {
                        CubePack cube = options.get(index);
                        adjust(fragment, root, cube, verified.get(cube), current, activeVerified);
                    })
                    .setNeutralButton("退出 GR", (dialog, which) -> restore(fragment, root, activeVerified))
                    .setNegativeButton("取消", null).show();
        } catch (ReflectiveOperationException failure) {
            fail(root, failure);
        }
    }

    private void adjust(Object fragment, View root, CubePack cube, String nativeValue, Selection current, String activeVerified) {
        Context context = root.getContext();
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * context.getResources().getDisplayMetrics().density);
        box.setPadding(padding, padding, padding, 0);
        TextView label = new TextView(context);
        SeekBar slider = new SeekBar(context);
        slider.setContentDescription("LUT 强度");
        slider.setMax(100);
        slider.setProgress(nativeValue.equals(current.value) ? current.percent : cube.style().defaultPercent());
        label.setText("强度 " + slider.getProgress() + "%");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view, int progress, boolean fromUser) {
                label.setText("强度 " + progress + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar view) {}
            @Override public void onStopTrackingTouch(SeekBar view) {}
        });
        box.addView(label);
        box.addView(slider);
        new AlertDialog.Builder(context).setTitle(cube.style().label()).setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("应用到拍摄", (dialog, action) -> apply(fragment, root, cube, nativeValue, slider.getProgress(), activeVerified))
                .show();
    }

    private void apply(Object fragment, View root, CubePack cube, String nativeValue, int percent, String activeVerified) {
        CaptureStyle style = cube.style();
        Profile requested = style.profile(percent);
        if (CaptureStyle.fromProfile(requested) == null) {
            restore(fragment, root, activeVerified);
            return;
        }
        long request = ++actionGeneration;
        Context context = root.getContext();
        IMPORT_READ.execute(() -> {
            try {
                boolean verified = styles.match(context, nativeValue) == cube;
                root.post(() -> {
                    if (request != actionGeneration || !root.isShown()) return;
                    if (verified) select(fragment, root, nativeValue, requested.lutPercent);
                    else tell(root, "LUT 导入内容已变化。请重新打开 GR 拍摄配置。");
                });
            } catch (ReflectiveOperationException failure) {
                root.post(() -> fail(root, failure));
            }
        });
    }

    private void select(Object fragment, View root, String value, int percent) {
        try {
            if (!active(fragment, root)) return;
            Selection before = ports.current(fragment);
            if (before == null) return;
            try {
                if (ports.select(fragment, value, percent)) {
                    rememberSelection(before, value);
                    return;
                }
            } catch (ReflectiveOperationException failure) {
                XposedBridge.log(failure);
            }

            // Fr can commit the filter before the degree call fails. Roll back only our
            // own partial selection while it still owns the same supported photo route.
            Selection partial = ports.current(fragment);
            if (partial != null && value.equals(partial.value) && !partial.matches(before)
                    && !rollBackSelection(fragment, before)) {
                Selection remaining = ports.current(fragment);
                if (remaining != null && value.equals(remaining.value)) rememberSelection(before, value);
                tell(root, "相机只应用了部分设置。请检查原生滤镜和强度。");
                return;
            }
            tell(root, "相机当前无法应用该滤镜。");
        } catch (ReflectiveOperationException failure) {
            fail(root, failure);
        }
    }

    private boolean rollBackSelection(Object fragment, Selection before) {
        try {
            return ports.select(fragment, before.value, before.percent);
        } catch (ReflectiveOperationException failure) {
            XposedBridge.log(failure);
            return false;
        }
    }

    private void rememberSelection(Selection before, String value) {
        if (!before.value.equals(lastApplied)) prior = before;
        lastApplied = value;
    }

    private void restore(Object fragment, View root, String activeVerified) {
        actionGeneration++;
        try {
            if (!active(fragment, root)) return;
            Selection current = ports.current(fragment);
            if (current == null) return;
            Selection restore = current.value.equals(lastApplied) ? prior : null;
            if ((restore == null || current.value.equals(restore.value)) && current.value.equals(activeVerified)) {
                restore = new Selection(ports.originalValue, 100);
            }
            if (restore != null && !current.matches(restore) && !ports.select(fragment, restore.value, restore.percent)) {
                tell(root, "相机无法恢复先前滤镜。请在原生滤镜面板选择「原图」。");
                return;
            }
            prior = null;
            lastApplied = null;
        } catch (ReflectiveOperationException failure) {
            fail(root, failure);
        }
    }

    private boolean active(Object fragment, View root) throws ReflectiveOperationException {
        return enabled && root.isAttachedToWindow() && root.isShown() && ports.photo(fragment);
    }

    private static void fail(View root, ReflectiveOperationException failure) {
        XposedBridge.log(failure);
        if (root.isShown()) tell(root, "相机 GR 接口暂不可用。");
    }

    private static void tell(View root, String message) {
        Toast.makeText(root.getContext(), message, Toast.LENGTH_SHORT).show();
    }
}
