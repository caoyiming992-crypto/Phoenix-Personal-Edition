package org.phoenixpersonal.gr.palette;

import android.app.Activity;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import org.json.JSONException;
import org.json.JSONObject;

/** A bounded snapshot of package metadata and the options actually observed in this process. */
public final class DiagnosticManifest {
    private static final String CAMERA = "com.android.camera";
    private static int embeddedCode;
    private static String embeddedName;
    private static int generation, queryGeneration;
    private static long queryElapsed;
    private static CameraUiOptions.ReadStatus queryStatus;
    private static CameraUiOptions readOptions, dockOptions;
    private static Integer copyQuality;
    private static Dock dock = Dock.UNOBSERVED;

    public enum Dock { UNOBSERVED, WAITING, INACTIVE, CONFIGURED, PAUSED }

    private DiagnosticManifest() {}

    /** Called by the staged entry points with the same build inputs as the Addon manifest. */
    public static synchronized void loadedAddon(int versionCode, String versionName) {
        embeddedCode = versionCode;
        embeddedName = versionName;
    }

    public static synchronized void session(int current, Dock state) {
        generation = current;
        dock = state;
        dockOptions = null;
        copyQuality = null;
    }

    public static synchronized void queried(int current, CameraUiOptions.ReadStatus status, CameraUiOptions options) {
        if (current != generation) return;
        queryGeneration = current;
        queryElapsed = SystemClock.elapsedRealtime();
        queryStatus = status;
        readOptions = options;
    }

    public static synchronized void copyChecked(int quality) { copyQuality = quality; }

    public static synchronized void dockConfigured(CameraUiOptions options) {
        dockOptions = options;
        dock = Dock.CONFIGURED;
    }

    public static synchronized void dockDetached() {
        dockOptions = null;
        dock = Dock.WAITING;
    }

    private static Object safeVersion(String version) {
        return version != null && version.matches("[a-zA-Z0-9._+~-]{1,96}") ? version : JSONObject.NULL;
    }

    private static JSONObject installed(Activity owner, String pkg) throws JSONException {
        JSONObject result = new JSONObject().put("package", pkg)
                .put("version_code", JSONObject.NULL).put("version_name", JSONObject.NULL);
        try {
            PackageInfo info = owner.getPackageManager().getPackageInfo(pkg, 0);
            return result.put("status", "VISIBLE").put("version_code", info.getLongVersionCode())
                    .put("version_name", safeVersion(info.versionName));
        } catch (PackageManager.NameNotFoundException e) {
            return result.put("status", "NOT_VISIBLE_OR_NOT_INSTALLED");
        } catch (SecurityException e) {
            return result.put("status", "ACCESS_DENIED");
        }
    }

    private static JSONObject localOptions(Activity owner, boolean receiptsEnabled) throws JSONException {
        JSONObject result = new JSONObject().put("fault_receipt_grant_enabled", receiptsEnabled);
        try {
            String raw = owner.getSharedPreferences(CameraUiOptions.PREFS, 0).getString(CameraUiOptions.VALUE, null);
            CameraUiOptions options = raw == null ? CameraUiOptions.defaults() : CameraUiOptions.decode(new JSONObject(raw));
            return result.put("source", raw == null ? "BUILTIN_DEFAULTS" : "PERSISTED").put("options", options.json());
        } catch (JSONException | IllegalArgumentException | ClassCastException invalid) {
            return result.put("source", "INVALID").put("options", JSONObject.NULL);
        }
    }

    private static JSONObject cameraOptions() throws JSONException {
        JSONObject effective = new JSONObject().put("session_generation", generation == 0 ? JSONObject.NULL : generation)
                .put("dock_state", dock.name()).put("dock_options", JSONObject.NULL)
                .put("copy_eligible_at_check", copyQuality == null ? JSONObject.NULL : copyQuality >= 0)
                .put("copy_quality_at_check", copyQuality == null || copyQuality < 0 ? JSONObject.NULL : copyQuality);
        if (dockOptions != null) {
            JSONObject source = dockOptions.json();
            effective.put("dock_options", new JSONObject(source, new String[]{
                    "partitioned", "shutter", "hz", "pad_haptics", "track_material", "track_depth", "local_glass",
                    "control_motion", "mode_haptics", "lens_haptics", "ev_haptics"}));
        }
        return new JSONObject().put("last_query_status", queryStatus == null ? "NOT_READ" : queryStatus.name())
                .put("query_session_generation", queryStatus == null ? JSONObject.NULL : queryGeneration)
                .put("query_elapsed_ms", queryStatus == null ? JSONObject.NULL : queryElapsed)
                .put("read_options", readOptions == null ? JSONObject.NULL : readOptions.json())
                .put("effective", effective);
    }

    static synchronized JSONObject freeze(Activity owner, String process, CameraDiagnosticsCenter.FaultInbox inbox)
            throws JSONException {
        boolean camera = "CAMERA".equals(process);
        if (!(camera ? CAMERA : CameraUiOptions.PACKAGE).equals(owner.getPackageName())
                || camera != (inbox == null) || !camera && !"ADDON".equals(process))
            throw new JSONException("unexpected diagnostic owner");
        JSONObject embedded = new JSONObject().put("package", CameraUiOptions.PACKAGE)
                .put("status", embeddedCode == 0 ? "UNSTAMPED" : "BUILD_STAMP")
                .put("version_code", embeddedCode == 0 ? JSONObject.NULL : embeddedCode)
                .put("version_name", safeVersion(embeddedName));
        JSONObject addonPackage = installed(owner, CameraUiOptions.PACKAGE);
        JSONObject cameraPackage = installed(owner, CAMERA);
        JSONObject packages = new JSONObject().put("host_installed", camera ? cameraPackage : addonPackage)
                .put("addon_installed", addonPackage).put("camera_installed", cameraPackage)
                .put("loaded_addon_code", embedded);
        return new JSONObject().put("schema", 2).put("process", process)
                .put("export_epoch_ms", System.currentTimeMillis()).put("export_elapsed_ms", SystemClock.elapsedRealtime())
                .put("versions", packages).put(camera ? "camera_configuration" : "addon_configuration",
                        camera ? cameraOptions() : localOptions(owner, inbox.enabled()));
    }
}
