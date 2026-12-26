package org.phoenixpersonal.gr.palette;

import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.os.SystemClock;
import android.provider.MediaStore;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.EnumMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Process memory only. All exported words come from fixed dictionaries; values are bounded integers. */
public final class CameraDiagnostics {
    private CameraDiagnostics() {}
    private static final String CAMERA = "com.android.camera", ADDON = "org.phoenixpersonal.gr";
    private static final int CAPACITY = 96;
    private static final long START = SystemClock.elapsedRealtime();
    private static volatile Application cameraProcess;
    private static volatile WeakReference<Activity> cameraPage = new WeakReference<>(null);
    private static final ArrayDeque<Entry> events = new ArrayDeque<>(CAPACITY);
    private static final EnumMap<Stage, Entry> last = new EnumMap<>(Stage.class);
    private static long sequence, dropped;

    public enum Stage {
        LOAD("identity_verified"),
        HOOK("camera_hooks candy_hooks touch_hooks lifecycle ready copy_observer document_result mode_setup view_lens motion_events motion_eis"),
        MOTION("ordinary preview_only motion_ready color_copy steady_copy copy_failed direct_payload direct_stream direct_original eis_surface eis_no_surface eis_start_target eis_error"),
        CONFIG("READ_ENABLED READ_DISABLED SESSION_ONLY_ENABLED SESSION_ONLY_DISABLED NO_RESPONSE DENIED INVALID PROVIDER_ERROR"),
        LIFECYCLE("entered released"), MODE("selected"),
        ATTACH("host_wait_setup host_unavailable root_missing root_or_geometry_incompatible dock_bound"),
        IDENTITY("cached_loader_match cached_loader_mismatch preview_abi_unavailable preview_not_bound package_mismatch activity_missing"),
        PRIVACY("keyguard_unknown keyguard_locked secure_intent"),
        LUT("adjustments personal gr3-pos gr3-neg gr4-pos gr4-neg gr4-cine-g gr4-cine-y gr3-pos-r3-v1 gr3-neg-r3-v1 gr4-pos-r3-v1 gr4-neg-r3-v1"
                + " gr3-pos-reference-v1 gr3-neg-reference-v1 gr4-pos-reference-v1 gr4-neg-reference-v1"
                + " gr3-pos-reference-v2 gr3-neg-reference-v2 gr4-pos-reference-v2 gr4-neg-reference-v2"),
        MODE_RAIL(GLASS_STATES), STRENGTH(GLASS_STATES), SETTINGS_GLASS(GLASS_STATES), PALETTE_FIELD(GLASS_STATES),
        SHUTTER("accepted unconfirmed"),
        COPY("published readback_unconfirmed failed queue_full skipped"),
        RECIPE("store_unavailable reclaim_failed save_failed prepare_failed"),
        MARK("user_report");

        private final String[] states;
        Stage(String states) { this.states = states.split(" "); }
        String known(String state) {
            if (state == null || state.length() > 40) return null;
            for (String word : states) if (word.equals(state)) return word;
            return null;
        }
    }

    private static final String GLASS_STATES = "background-replaced no-labels detached hidden no-selection local-labels-drawn "
            + "local-rows-submitted local-ticks-submitted solid light plain thermal deadline canvas-software view-software "
            + "api-unavailable unsupported-api shader-unavailable effect-bind-failed color-filter asset-unavailable "
            + "local-field-submitted source-unavailable flat other";

    private static final class Entry {
        final long seq, elapsed;
        final Stage stage;
        final String state, error;
        final int[] values;
        final String[] frames;
        Entry(Stage stage, String state, int[] values, String error, String[] frames) {
            this.stage = stage; this.state = state; this.values = values; this.error = error; this.frames = frames;
            seq = ++sequence;
            elapsed = Math.max(0, SystemClock.elapsedRealtime() - START);
        }
        JSONObject json() throws JSONException {
            JSONArray parameters = new JSONArray();
            for (int value : values) parameters.put(value);
            JSONObject row = new JSONObject().put("seq",seq).put("elapsedMs",elapsed).put("stage",stage.name())
                    .put("state",state).put("params",parameters);
            if (error != null) row.put("error",error).put("frames",new JSONArray(Arrays.asList(frames)));
            return row;
        }
    }

    /** Called only after the Addon's existing package, process, version and ownership checks. */
    public static void beginCamera(Application app) {
        if (app == null || app.getBaseContext() == null || !CAMERA.equals(Application.getProcessName()) || !CAMERA.equals(app.getPackageName())
                || app.getApplicationInfo().uid != Process.myUid()) return;
        cameraProcess = app;
        record(Stage.LOAD, "identity_verified");
    }

    public static void resumed(Activity activity) { if (cameraProcess != null) cameraPage = new WeakReference<>(activity); }
    public static void paused(Activity activity) { if (cameraPage.get() == activity) cameraPage.clear(); }
    public static boolean inCameraProcess() { return cameraProcess != null; }

    public static boolean record(Stage stage, String state, int... values) {
        return cameraProcess != null && append(stage,state,values,null,null);
    }

    public static void error(Stage stage, String state, Throwable failure, int... values) {
        if (cameraProcess == null || failure == null) return;
        String category = failure instanceof SecurityException ? "PERMISSION" : failure instanceof IOException ? "IO"
                : failure instanceof OutOfMemoryError ? "MEMORY" : failure instanceof LinkageError
                || failure instanceof ReflectiveOperationException ? "ABI" : failure instanceof IllegalArgumentException
                || failure instanceof JSONException ? "FORMAT" : failure instanceof IllegalStateException ? "STATE" : "OTHER";
        try {
            append(stage,state,values,category,failure);
        } catch (OutOfMemoryError noSpaceForDiagnostics) {
            // The caller must still handle the original capture/save failure.
        }
    }

    // We export only this fixed site dictionary and source line numbers. Never retain the Throwable itself.
    private static String[] frames(Throwable failure) {
        String[] result = new String[3];
        int count = 0;
        StackTraceElement[] trace = failure.getStackTrace();
        for (int i=0; i<Math.min(24,trace.length) && count<result.length; i++) {
            StackTraceElement frame = trace[i];
            String site;
            switch (frame.getClassName()) {
                case "org.phoenixpersonal.gr.capture.AddonPhotoCopy": site = "photo_copy"; break;
                case "org.phoenixpersonal.gr.capture.CameraPaletteHost": site = "host"; break;
                case "org.phoenixpersonal.gr.capture.CandyPalettePreview": site = "renderer"; break;
                case "org.phoenixpersonal.gr.runtime.CameraPaletteRuntime": site = "lifecycle"; break;
                case "org.phoenixpersonal.gr.xposed.LiveCameraHooks": site = "registration"; break;
                case "org.phoenixpersonal.gr.xposed.StillCopyHooks": site = "copy_registration"; break;
                default: continue;
            }
            result[count++] = site + "#" + Math.max(0,Math.min(65535,frame.getLineNumber()));
        }
        return Arrays.copyOf(result,count);
    }

    private static synchronized boolean append(Stage stage, String input, int[] parameters, String error, Throwable failure) {
        if (stage == null || parameters == null || parameters.length > 4) return false;
        String state = stage.known(input);
        if (state == null) return false;
        Entry previous = last.get(stage);
        if (stage != Stage.MARK && previous != null && previous.state == state
                && java.util.Objects.equals(error,previous.error) && Arrays.equals(previous.values,parameters)) return false;
        Entry item = new Entry(stage,state,parameters.clone(),error,failure == null || failure instanceof OutOfMemoryError ? new String[0] : frames(failure));
        if (events.size() == CAPACITY) {
            Entry old = events.removeFirst();
            if (last.get(old.stage) == old) last.remove(old.stage);
            dropped++;
        }
        events.addLast(item);
        last.put(stage,item);
        return true;
    }

    public static void startup(Activity owner, String stage, String state, int generation) {
        if (cameraProcess == null || owner == null || owner != cameraPage.get() || state == null || state.length() > 256) return;
        boolean changed;
        switch (stage) {
            case "resume": case "pause": changed=record(Stage.LIFECYCLE,state,generation); break;
            case "config": changed=record(Stage.CONFIG,state,generation); break;
            case "mode":
                try { changed=record(Stage.MODE,"selected",generation,Integer.parseInt(state)); }
                catch (NumberFormatException ignored) { return; }
                break;
            case "attach": changed=record(Stage.ATTACH,state,generation); break;
            case "privacy": changed=record(Stage.PRIVACY,state,generation); break;
            case "host_identity":
                int split = state.indexOf(' ');
                String category = split < 0 ? state : state.substring(0,split);
                int flags = (state.contains(" definition_matches_cache=true") ? 1 : 0)
                        | (state.contains(" context_matches_definition=true") ? 2 : 0)
                        | (state.contains(" engine_defined_by_activity_loader=true") ? 4 : 0)
                        | (state.contains(" renderer_defined_by_activity_loader=true") ? 8 : 0)
                        | (state.endsWith(" observation=rejected") ? 16 : 0);
                changed=record(Stage.IDENTITY,category,generation,flags);
                break;
            default: return;
        }
        if (changed) CameraFaultReceipt.observe(owner,stage,state,generation);
    }

    public static int revision(long value) { return (int)Math.max(-1L,Math.min(Integer.MAX_VALUE,value)); }

    static void glass(Context owner, String region, String state, int mode, int depth, int thermal, int flags) {
        Stage stage;
        switch (region) {
            case "mode-rail": stage=Stage.MODE_RAIL; break;
            case "strength": stage=Stage.STRENGTH; break;
            case "settings-title": stage=Stage.SETTINGS_GLASS; break;
            case "palette-field": stage=Stage.PALETTE_FIELD; break;
            default: return;
        }
        if (cameraProcess == null && !isAddon(owner)) return;
        append(stage,stage.known(state) == null ? "other" : state,new int[]{mode,depth,thermal,flags},null,null);
    }

    private static boolean isAddon(Context context) {
        if (context == null || !ADDON.equals(Application.getProcessName()) || !ADDON.equals(context.getPackageName())) return false;
        Context application = context.getApplicationContext();
        return application != null && ADDON.equals(application.getPackageName())
                && application.getApplicationInfo().uid == Process.myUid();
    }

    private static String owner(Context context) {
        if (context == null) return "UNKNOWN";
        boolean camera = cameraProcess != null && context instanceof Activity && cameraPage.get() == context
                && CAMERA.equals(Application.getProcessName()) && CAMERA.equals(context.getPackageName())
                && cameraProcess == context.getApplicationContext() && context.getApplicationInfo().uid == Process.myUid();
        if (!camera && (cameraProcess != null || !isAddon(context))) return "UNKNOWN";
        try {
            KeyguardManager lock = context.getSystemService(KeyguardManager.class);
            if (lock == null || lock.isKeyguardLocked() || lock.isDeviceLocked()) return "UNKNOWN";
        } catch (SecurityException unavailable) {
            return "UNKNOWN";
        }
        if (camera) {
            Intent intent = ((Activity)context).getIntent();
            String action = intent == null ? null : intent.getAction();
            if (MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE.equals(action)
                    || MediaStore.ACTION_IMAGE_CAPTURE_SECURE.equals(action)) return "UNKNOWN";
        }
        return camera ? "CAMERA" : "ADDON";
    }

    public static boolean markFailure(Context context) {
        if ("UNKNOWN".equals(owner(context))) return false;
        append(Stage.MARK,"user_report",new int[0],null,null);
        return true;
    }

    public static JSONObject snapshot(Context context) throws JSONException {
        String process = owner(context);
        boolean available = !"UNKNOWN".equals(process);
        Entry[] captured;
        long evicted;
        synchronized (CameraDiagnostics.class) {
            evicted = available ? dropped : 0;
            captured = available ? events.toArray(new Entry[0]) : new Entry[0];
        }
        JSONArray rows = new JSONArray();
        for (Entry event : captured) rows.put(event.json());
        return new JSONObject().put("schema",1).put("process",process).put("status",available ? "AVAILABLE" : "UNAVAILABLE")
                .put("capacity",CAPACITY).put("dropped",evicted).put("events",rows);
    }
}
