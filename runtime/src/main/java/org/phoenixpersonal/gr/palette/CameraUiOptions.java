package org.phoenixpersonal.gr.palette;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/** Personal presentation preferences. Camera reads the Addon's value once per resume. */
public final class CameraUiOptions {
    public static final String PACKAGE = "org.phoenixpersonal.gr";
    public static final String ACTION = PACKAGE + ".UI_SETTINGS";
    public static final String AUTHORITY = PACKAGE + ".uioptions";
    public static final Uri URI = Uri.parse("content://" + AUTHORITY + "/camera-ui");
    public static final String PREFS = "phoenix-camera-options";
    public static final String VALUE = "options";
    private static final Executor READER = Executors.newSingleThreadExecutor(r -> new Thread(r, "phoenix-options"));
    private static Consumer<Boolean> nativeShortcut;
    private static volatile boolean diagnosticsEnabled;
    public static boolean diagnosticsEnabled() { return diagnosticsEnabled; }
    public static void setDiagnosticsEnabled(boolean enabled) { diagnosticsEnabled = enabled; }
    public static void bindNativeShortcut(Consumer<Boolean> action) {
        nativeShortcut = action;
        action.accept(false);
    }
    public static void nativeShortcutEnabled(boolean enabled) {
        if (nativeShortcut != null) nativeShortcut.accept(enabled);
    }
    public final boolean enabled, partitioned, padHaptics, grouped;
    public final int refreshRate, shutterPosition;
    public final int trackMaterial, trackDepth, copyQuality, localGlass;
    public final boolean controlMotion, modeHaptics, lensHaptics, evHaptics, saveCopy;
    public final boolean startupDiagnostics, steadyMotion;
    public static final int MOTION_OFF=0, MOTION_COPY=1, MOTION_DIRECT=2;
    public final int motionOutput;

    public CameraUiOptions(boolean enabled, boolean partitioned, int shutterPosition, int refreshRate,
            boolean padHaptics, boolean grouped, boolean controlMotion, boolean modeHaptics,
            boolean lensHaptics, boolean evHaptics, boolean saveCopy, int trackMaterial, int trackDepth, int copyQuality) {
        this(enabled, partitioned, shutterPosition, refreshRate, padHaptics, grouped, controlMotion,
                modeHaptics, lensHaptics, evHaptics, saveCopy, trackMaterial, trackDepth, copyQuality, 2, false, MOTION_OFF, false);
    }

    private CameraUiOptions(boolean enabled, boolean partitioned, int shutterPosition, int refreshRate,
            boolean padHaptics, boolean grouped, boolean controlMotion, boolean modeHaptics,
            boolean lensHaptics, boolean evHaptics, boolean saveCopy, int trackMaterial, int trackDepth, int copyQuality,
            int localGlass, boolean startupDiagnostics, int motionOutput, boolean steadyMotion) {
        if (shutterPosition < 0 || shutterPosition > 2 || refreshRate != 0 && refreshRate != 60 && refreshRate != 120)
            throw new IllegalArgumentException("不支持的快门位置或刷新率");
        this.enabled = enabled;
        this.partitioned = partitioned;
        this.shutterPosition = shutterPosition;
        this.refreshRate = refreshRate;
        this.padHaptics = padHaptics;
        this.grouped = grouped;
        this.controlMotion = controlMotion;
        this.modeHaptics = modeHaptics;
        this.lensHaptics = lensHaptics;
        this.evHaptics = evHaptics;
        this.saveCopy = saveCopy;
        if (motionOutput < MOTION_OFF || motionOutput > MOTION_DIRECT) throw new IllegalArgumentException("实况保存方式无效");
        this.motionOutput = motionOutput;
        this.steadyMotion = steadyMotion;
        this.startupDiagnostics = startupDiagnostics;
        if (trackMaterial < -1 || trackMaterial > 1 || trackDepth < 0 || trackDepth > 100)
            throw new IllegalArgumentException("无效的刻度材质");
        this.trackMaterial = trackMaterial;
        this.trackDepth = trackDepth;
        if (localGlass < 0 || localGlass > 2) throw new IllegalArgumentException("无效的局部材质");
        this.localGlass = localGlass;
        if (copyQuality < 0 || copyQuality > 2) throw new IllegalArgumentException("个人副本画质档位无效");
        this.copyQuality = copyQuality;
    }

    public static CameraUiOptions defaults() {
        return new CameraUiOptions(true, false, 0, 0, true, false, true, true, true, true, false, -1, 100, 1);
    }

    public JSONObject json() throws JSONException {
        return new JSONObject().put("schema", 1).put("enabled", enabled).put("partitioned", partitioned)
                .put("shutter", shutterPosition).put("hz", refreshRate).put("pad_haptics", padHaptics)
                .put("grouped", grouped).put("control_motion", controlMotion).put("mode_haptics", modeHaptics)
                .put("lens_haptics", lensHaptics).put("ev_haptics", evHaptics).put("save_copy", saveCopy)
                .put("track_material", trackMaterial).put("track_depth", trackDepth).put("copy_quality", copyQuality)
                .put("motion_output", motionOutput).put("steady_motion", steadyMotion)
                .put("local_glass", localGlass).put("startup_diagnostics", startupDiagnostics);
    }

    public static CameraUiOptions decode(JSONObject value) throws JSONException {
        if (!Integer.valueOf(1).equals(value.get("schema"))) throw new JSONException("设置格式版本不受支持");
        for (String key : new String[]{"enabled", "partitioned", "pad_haptics", "grouped", "control_motion",
                "mode_haptics", "lens_haptics", "ev_haptics", "save_copy"})
            if (!(value.get(key) instanceof Boolean)) throw new JSONException("设置类型错误 " + key);
        if (!(value.get("hz") instanceof Integer) || !(value.get("shutter") instanceof Integer)
                || !(value.get("track_material") instanceof Integer) || !(value.get("track_depth") instanceof Integer)
                || !(value.get("copy_quality") instanceof Integer))
            throw new JSONException("档位类型错误");
        if (value.has("local_glass") && !(value.get("local_glass") instanceof Integer))
            throw new JSONException("局部材质类型错误");
        for (String key : new String[]{"startup_diagnostics","motion_copy","steady_motion"})
            if (value.has(key) && !(value.get(key) instanceof Boolean)) throw new JSONException("开关类型错误 " + key);
        if (value.has("motion_output") && !(value.get("motion_output") instanceof Integer))
            throw new JSONException("实况保存方式类型错误");
        return new CameraUiOptions(value.getBoolean("enabled"), value.getBoolean("partitioned"),
                value.getInt("shutter"), value.getInt("hz"), value.getBoolean("pad_haptics"), value.getBoolean("grouped"),
                value.getBoolean("control_motion"), value.getBoolean("mode_haptics"), value.getBoolean("lens_haptics"),
                value.getBoolean("ev_haptics"), value.getBoolean("save_copy"), value.getInt("track_material"),
                value.getInt("track_depth"), value.getInt("copy_quality"), value.optInt("local_glass", 2),
                value.optBoolean("startup_diagnostics", false), value.optInt("motion_output",
                        value.optBoolean("motion_copy", false) ? MOTION_COPY : MOTION_OFF),
                value.optBoolean("steady_motion", false));
    }

    public static CameraUiOptions local(Context addon) throws JSONException {
        String value = addon.getSharedPreferences(PREFS, 0).getString(VALUE, null);
        return value == null ? defaults() : decode(new JSONObject(value));
    }

    /** Options only. A standard URI grant also makes the private provider visible to the camera UID. */
    public static void shareWithCamera(Context addon) {
        addon.grantUriPermission("com.android.camera", URI, Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    }

    public static void shareOnFirstLaunch(Context addon) {
        SharedPreferences prefs = addon.getSharedPreferences(PREFS, 0);
        if (prefs.getBoolean("initial_grant_checked", false)) return;
        if (!prefs.edit().putBoolean("initial_grant_checked", true).commit()) return;
        try {
            PackageInfo info = addon.getPackageManager().getPackageInfo(addon.getPackageName(), 0);
            // Older versions have no marker. An update may have an explicit revocation to preserve.
            if (info.firstInstallTime > 0 && info.firstInstallTime == info.lastUpdateTime) shareWithCamera(addon);
        } catch (PackageManager.NameNotFoundException unavailable) {
            // Installation history could not be established. Settings still offers an explicit grant.
        }
    }

    public enum ReadStatus { READ, SESSION_ONLY, NO_RESPONSE, DENIED, INVALID, PROVIDER_ERROR }

    public static final class ReadResult {
        public final ReadStatus status;
        public final CameraUiOptions options;

        private ReadResult(ReadStatus status, CameraUiOptions options) {
            this.status = status;
            this.options = options;
        }
    }

    public static void read(Activity camera, Consumer<ReadResult> ready) {
        READER.execute(() -> {
            ReadResult result = readSnapshot(camera.getContentResolver());
            camera.runOnUiThread(() -> ready.accept(result));
        });
    }

    private static ReadResult readSnapshot(android.content.ContentResolver resolver) {
        CameraUiOptions options;
        try (Cursor value = resolver.query(URI, new String[]{VALUE}, null, null, null)) {
            if (value == null) return new ReadResult(ReadStatus.NO_RESPONSE, null);
            int column = value.getColumnIndex(VALUE);
            if (column < 0 || !value.moveToFirst() || value.isNull(column))
                return new ReadResult(ReadStatus.INVALID, null);
            try {
                options = decode(new JSONObject(value.getString(column)));
            } catch (JSONException | IllegalArgumentException invalid) {
                return new ReadResult(ReadStatus.INVALID, null);
            }
        } catch (SecurityException denied) {
            return new ReadResult(ReadStatus.DENIED, null);
        } catch (RuntimeException unavailable) {
            return new ReadResult(ReadStatus.PROVIDER_ERROR, null);
        }
        try {
            for (android.content.UriPermission grant : resolver.getPersistedUriPermissions())
                if (URI.equals(grant.getUri()) && grant.isReadPermission()) return new ReadResult(ReadStatus.READ, options);
            resolver.takePersistableUriPermission(URI, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return new ReadResult(ReadStatus.READ, options);
        } catch (RuntimeException persistenceUnavailable) {
            // The query above already succeeded. Subsequent resumes must obtain a fresh read.
            return new ReadResult(ReadStatus.SESSION_ONLY, options);
        }
    }

    public static void open(Context context) {
        context.startActivity(new Intent(ACTION).setClassName(PACKAGE, PACKAGE + ".RecipeLibraryActivity"));
    }
}
