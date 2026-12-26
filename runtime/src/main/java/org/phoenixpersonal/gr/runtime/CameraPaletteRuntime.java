package org.phoenixpersonal.gr.runtime;

import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.Intent;
import android.database.ContentObserver;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CaptureResult;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.phoenixpersonal.gr.capture.CameraPaletteHost;
import org.phoenixpersonal.gr.capture.CameraPaletteHost.Route;
import org.phoenixpersonal.gr.capture.CameraJpegCapture;
import org.phoenixpersonal.gr.capture.PreviewRevisions;
import org.phoenixpersonal.gr.lens.CameraLensRouter;
import org.phoenixpersonal.gr.lens.CameraLensRouter.Selection;
import org.phoenixpersonal.gr.palette.NativePaletteEntry;
import org.phoenixpersonal.gr.palette.CameraUiOptions;
import org.phoenixpersonal.gr.palette.CameraDiagnosticsCenter;
import org.phoenixpersonal.gr.palette.DiagnosticManifest;
import org.phoenixpersonal.gr.palette.CameraDiagnostics;
import org.phoenixpersonal.gr.palette.NativeControlMotion;
import org.phoenixpersonal.gr.palette.PaletteDock;
import org.phoenixpersonal.gr.quality.AdvancedQuality;

/** The same lifetime and mode adapter is used by the Camera patch and by the scoped Addon. */
public final class CameraPaletteRuntime implements Application.ActivityLifecycleCallbacks {
    public static final String CAMERA = "com.android.camera.Camera";
    public static final String MODULE = "com.android.camera.module.Camera2Module";
    public static final String BASE_MODULE = "com.android.camera.module.r";
    private static final String TAG = "PhoenixLivePalette";
    private static final String PILOT_TAG = "PhoenixPilotR1";
    private static volatile CameraPaletteRuntime installed;
    private enum AttachEvent { RESUME, MODE_SETUP, GEOMETRY, LAYOUT }

    private final Class<?> camera;
    private final Class<?> photoModule;
    private final Method moduleHost;
    private final Field currentModule;
    private final Method moduleIndex;
    private final Method cameraId;
    private final Method mivi;
    private final Object capabilities;
    private final Method front;
    private final Method heic;
    private final Method global;
    private final Method intent;
    private final Method running;
    private final Method component;
    private final Class<?> liveType;
    private final Method live;
    private final CameraLensRouter lenses;
    private boolean personalPhotoSave;
    private volatile Activity resumed;
    private volatile Selection activeLens = Selection.UNAVAILABLE;
    private int lastCameraId = -1;
    private Object lastModule;
    private volatile int resumeGeneration;
    private volatile boolean controlsEnabled;
    private CameraUiOptions activeOptions;
    private volatile boolean temporary;
    private CameraPaletteHost boundHost;
    private PaletteDock boundDock;
    private View rejectedRoot;
    private int hostAttempts;
    private View rootDecor;
    private ViewTreeObserver rootObserver;
    private ViewTreeObserver.OnGlobalLayoutListener rootListener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable rootProbe, rootTimeout;
    private Runnable configRetry;
    private ContentObserver optionsObserver;
    private int optionsRead;
    private String previousAttachTrace;
    private String previousHostIdentity;
    private CameraUiOptions.ReadStatus previousReadWarning;
    private int previousMode = Integer.MIN_VALUE;
    private boolean reported;
    private final boolean pilot;
    private String previousModeTrace;
    private final Object motionToken = new Object();

    private CameraPaletteRuntime(ClassLoader loader, boolean pilot) throws ReflectiveOperationException {
        this.pilot = pilot;
        camera = type(loader, CAMERA);
        photoModule = type(loader, MODULE);
        moduleHost = camera.getMethod("Kq");
        currentModule = moduleHost.getReturnType().getDeclaredField("o");
        currentModule.setAccessible(true);
        moduleIndex = type(loader, BASE_MODULE).getMethod("getModuleIndex");
        cameraId = type(loader, BASE_MODULE).getMethod("getActualCameraId");
        Class<?> configuration = type(loader, "Je.c");
        capabilities = type(loader, "Je.c$b").getField("a").get(null);
        mivi = configuration.getMethod("k2");
        Class<?> settings = type(loader, "com.android.camera.data.data.j");
        front = settings.getMethod("v0");
        heic = settings.getMethod("F0");
        Class<?> repositories = type(loader, "g2.a");
        global = repositories.getMethod("g");
        intent = global.getReturnType().getMethod("O");
        running = repositories.getMethod("a");
        component = type(loader, "Wh.b").getMethod("x", Class.class);
        liveType = type(loader, "r2.B");
        live = liveType.getMethod("isSwitchOn", int.class);
        CameraLensRouter router = null;
        try {
            router = CameraLensRouter.bind(loader, type(loader, BASE_MODULE), Build.DEVICE);
        } catch (ReflectiveOperationException | LinkageError failure) {
            Log.w(TAG, "Lens metadata ABI unavailable; using the neutral profile", failure);
        }
        lenses = router;
    }

    public static void install(Application application) {
        install(application, false);
    }

    public static boolean installPilot(Application application) {
        return install(application, true);
    }

    private static synchronized boolean install(Application application, boolean pilot) {
        if (pilot) Log.i(PILOT_TAG, "lifecycle enter");
        if (installed != null || !"com.android.camera".equals(Application.getProcessName())) {
            if (pilot) Log.i(PILOT_TAG, installed != null
                    ? "lifecycle reject already_installed" : "lifecycle reject process");
            return false;
        }
        try {
            CameraPaletteRuntime runtime = new CameraPaletteRuntime(application.getClassLoader(), pilot);
            application.registerActivityLifecycleCallbacks(runtime);
            installed = runtime;
            if (pilot) Log.i(PILOT_TAG, "lifecycle pass");
            return true;
        } catch (ReflectiveOperationException | LinkageError failure) {
            if (pilot) CameraDiagnostics.error(CameraDiagnostics.Stage.HOOK, "lifecycle", failure, 0);
            Log.w(pilot ? PILOT_TAG : TAG, "lifecycle fail: frozen mode ABI", failure);
            return false;
        }
    }

    /** Called by the full build only after its native per-shot adapter is assembled. */
    public static void installFull(Application application) {
        install(application);
        if (installed != null) {
            installed.personalPhotoSave = true;
            CameraPaletteHost.setCaptureConsumerAvailable(true);
        }
    }

    public static void photoChanged(Object module) {
        CameraPaletteRuntime runtime = installed;
        if (runtime == null) return;
        Activity activity = runtime.resumed;
        int generation = runtime.resumeGeneration;
        if (activity != null) activity.runOnUiThread(() -> {
            if (generation == runtime.resumeGeneration) runtime.refresh(activity, module);
        });
    }

    // Read the final switch state after the OEM transaction, never from the middle of a mutex update.
    public static void motionChanged() {
        CameraPaletteRuntime runtime = installed;
        if (runtime == null || !runtime.controlsEnabled) return;
        Activity owner = runtime.resumed;
        int generation = runtime.resumeGeneration;
        runtime.main.removeCallbacksAndMessages(runtime.motionToken);
        runtime.main.postAtTime(() -> {
            if (owner != null && generation == runtime.resumeGeneration) runtime.refresh(owner, null);
        }, runtime.motionToken, android.os.SystemClock.uptimeMillis());
    }

    /** After the frozen Camera setup consumer commits or rejects the next module. */
    public static void modeSetupCompleted(Activity activity) {
        CameraPaletteRuntime runtime = installed;
        if (runtime == null || runtime.resumed != activity) return;
        int generation = runtime.resumeGeneration;
        activity.runOnUiThread(() -> {
            if (runtime.resumed != activity || generation != runtime.resumeGeneration || !runtime.controlsEnabled) return;
            runtime.attachControls(activity, AttachEvent.MODE_SETUP);
            runtime.refresh(activity, null);
        });
    }

    public static boolean consumeBack(Activity activity) {
        return NativePaletteEntry.consumeBack(activity);
    }

    public static void previewGeometryChanged(Object module) {
        CameraPaletteRuntime runtime = installed;
        if (runtime == null) return;
        Activity activity = runtime.resumed;
        int generation = runtime.resumeGeneration;
        if (activity != null) activity.runOnUiThread(() -> {
            if (runtime.resumed == activity && generation == runtime.resumeGeneration && runtime.controlsEnabled) {
                if (runtime.lastModule != module) runtime.refresh(activity, module);
                if (runtime.lastModule != module) return;
                if (runtime.boundHost != null) runtime.attachControls(activity, AttachEvent.GEOMETRY);
                NativePaletteEntry.geometryChanged(activity);
            }
        });
    }

    public static void previewResult(CameraCaptureSession session, CaptureResult result) {
        CameraPaletteRuntime runtime = installed;
        if (runtime != null && runtime.lenses != null && runtime.lenses.observe(session, result)) {
            photoChanged(null);
        }
    }

    /** Re-read the active optical route at the accepted native request boundary. */
    public static boolean ordinaryStill(Object module, PreviewRevisions.Session session) {
        CameraPaletteRuntime runtime = installed;
        if (runtime == null || runtime.photoRoute(module) != Route.STILL) return false;
        return runtime.ownsCopy(module, session, Route.STILL);
    }

    public static boolean livePhoto(Object module, PreviewRevisions.Session session) {
        CameraPaletteRuntime runtime = installed;
        return runtime != null && runtime.photoRoute(module) == Route.MOTION
                && runtime.ownsCopy(module, session, Route.MOTION);
    }

    private boolean ownsCopy(Object module, PreviewRevisions.Session session, Route expected) {
        Activity owner = resumed;
        if (owner == null || !controlsEnabled) return false;
        // Recheck the actual intent and keyguard at shutter, including activity reuse.
        String block = privateUiBlock(owner);
        if (temporary ? expected != Route.MOTION || !lockCamera(owner, block) : block != null) return false;
        try {
            Object coordinator = moduleHost.invoke(owner);
            if (coordinator == null || currentModule.get(coordinator) != module) return false;
        } catch (ReflectiveOperationException failure) {
            report(failure);
            return false;
        }
        if (!activeLens.sameCamera(readLens(module))) {
            photoChanged(module);
            return false;
        }
        return CameraPaletteHost.ownsSession(module, session, expected);
    }

    private static Class<?> type(ClassLoader loader, String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    private Route photoRoute(Object module) {
        if (!photoModule.isInstance(module)) return modeResult(Route.OFF, "reject photo_module");
        try {
            int mode = (Integer) moduleIndex.invoke(module);
            if (mode != 0xa3) return modeResult(Route.OFF, pilot ? "reject mode=" + mode : null);
            if (!(Boolean) mivi.invoke(capabilities)) return modeResult(Route.OFF, "reject mivi");
            if ((Boolean) front.invoke(null)) return modeResult(Route.OFF, "reject front");
            if ((Boolean) heic.invoke(null)) return modeResult(Route.OFF, "reject heic");
            if ((Boolean) intent.invoke(global.invoke(null))) return modeResult(Route.OFF, "reject intent");
            Object liveSetting = component.invoke(running.invoke(null), liveType);
            if (liveSetting == null) return modeResult(Route.OFF, "reject missing_live_setting");
            if ((Boolean) live.invoke(liveSetting, mode))
                return pilot ? modeResult(Route.MOTION, "live_photo_preview") : modeResult(Route.OFF, "reject live_photo");
            return modeResult(Route.STILL, "pass");
        } catch (ReflectiveOperationException failure) {
            report(failure);
            return modeResult(Route.OFF, "fail reflection");
        }
    }

    private Route modeResult(Route route, String status) {
        if (pilot && !status.equals(previousModeTrace)) {
            previousModeTrace = status;
            if (route == Route.MOTION || route == Route.STILL)
                CameraDiagnostics.record(CameraDiagnostics.Stage.MOTION, route == Route.MOTION
                        ? (org.phoenixpersonal.gr.capture.AddonPhotoCopy.motionAtShutter() == 0 ? "preview_only" : "motion_ready") : "ordinary");
            Log.i(PILOT_TAG, "mode " + status);
        }
        return route;
    }

    private Selection readLens(Object module) {
        if (lenses == null || module == null) return Selection.UNAVAILABLE;
        try {
            return lenses.read(module);
        } catch (ReflectiveOperationException failure) {
            report(failure);
            return Selection.UNAVAILABLE;
        }
    }

    private void refresh(Activity activity, Object expected) {
        if (resumed != activity || !controlsEnabled) return;
        try {
            Object coordinator = moduleHost.invoke(activity);
            Object module = coordinator == null ? null : currentModule.get(coordinator);
            if (expected != null && module != expected) return;
            int mode = moduleIndex.getDeclaringClass().isInstance(module) ? (Integer) moduleIndex.invoke(module) : -1;
            if (mode != previousMode) {
                previousMode = mode;
                trace("mode", Integer.toString(mode));
            }
            Route route = mode == 0xa3 ? photoRoute(module) : Route.OFF;
            // Portrait inherits Camera2Module and its live filter callback. Its depth output stays OEM-owned.
            if (pilot && mode == 0xab && photoModule.isInstance(module)
                    && !(Boolean) intent.invoke(global.invoke(null)) && !(Boolean) front.invoke(null)) route = Route.PORTRAIT;
            NativePaletteEntry.setNativeMode(activity, mode);
            int id = route != Route.OFF ? (Integer) cameraId.invoke(module) : -1;
            Selection selection = readLens(module);
            if (id != lastCameraId || module != lastModule || !activeLens.sameCamera(selection)) {
                CameraPaletteHost.suspend(activity);
                lastCameraId = id;
                lastModule = module;
                activeLens = selection;
            }
            CameraPaletteHost.setMode(activity, module, route, selection.vendorRoleId,
                    selection.physicalCameraId, selection.profile);
        } catch (ReflectiveOperationException failure) {
            report(failure);
            NativePaletteEntry.setNativeMode(activity, -1);
            CameraPaletteHost.suspend(activity);
        }
    }

    private synchronized void report(Exception failure) {
        if (reported) return;
        reported = true;
        Log.w(pilot ? PILOT_TAG : TAG, "Camera mode capability unavailable", failure);
    }

    @Override public void onActivityResumed(Activity activity) {
        if (!camera.isInstance(activity)) {
            if (pilot) Log.i(PILOT_TAG, "resume reject activity=" + activity.getClass().getName());
            return;
        }
        if (resumed != null) onActivityPaused(resumed);
        resumed = activity;
        if (pilot) CameraDiagnostics.resumed(activity);
        int generation = ++resumeGeneration;
        if (pilot) DiagnosticManifest.session(generation, DiagnosticManifest.Dock.WAITING);
        if (pilot) CameraDiagnostics.startup(activity, "resume", "entered", generation);
        controlsEnabled = false;
        if (pilot) {
            ContentObserver observer = new ContentObserver(main) {
                @Override public void onChange(boolean selfChange) {
                    if (resumed == activity && generation == resumeGeneration)
                        readOptions(activity, generation, false);
                }
            };
            try {
                activity.getContentResolver().registerContentObserver(CameraUiOptions.URI, false, observer);
                optionsObserver = observer;
            } catch (SecurityException denied) {
                // The resume query still reports the URI grant status.
                trace("config_observer", "denied");
            }
            readOptions(activity, generation, true);
        } else {
            controlsEnabled = true;
            attachControls(activity, AttachEvent.RESUME);
            refresh(activity, null);
        }
    }

    private void readOptions(Activity activity, int generation, boolean first) {
        if (configRetry != null) main.removeCallbacks(configRetry);
        configRetry = null;
        int read = ++optionsRead;
        CameraUiOptions.read(activity, result -> {
            if (resumed != activity || generation != resumeGeneration || read != optionsRead) return;
            CameraUiOptions options = result.options;
            DiagnosticManifest.queried(generation, result.status, options);
            CameraUiOptions.setDiagnosticsEnabled(options != null && options.startupDiagnostics);
            if (options == null || result.status == CameraUiOptions.ReadStatus.SESSION_ONLY) {
                if (previousReadWarning != result.status) Log.w(PILOT_TAG, "startup stage=config gen=" + generation
                        + " pid=" + android.os.Process.myPid() + " status=" + result.status.name());
                previousReadWarning = result.status;
            } else previousReadWarning = null;
            if (options != null) trace("resume", "entered");
            trace("config", result.status.name() + (options == null ? "" : options.enabled ? "_ENABLED" : "_DISABLED"));
            if (first && result.status == CameraUiOptions.ReadStatus.NO_RESPONSE) {
                configRetry = () -> {
                    if (resumed == activity && generation == resumeGeneration) readOptions(activity, generation, false);
                };
                main.postDelayed(configRetry, 250);
                return;
            }
            controlsEnabled = options != null && options.enabled;
            if (!controlsEnabled) {
                disablePersonalUi(activity);
                return;
            }
            activeOptions = options;
            attachControls(activity, AttachEvent.RESUME);
            refresh(activity, null);
        });
    }

    private void trace(String stage, String value) {
        if (pilot) CameraDiagnostics.startup(resumed,stage,value,resumeGeneration);
        if (pilot && CameraUiOptions.diagnosticsEnabled()) Log.i(PILOT_TAG, "startup stage=" + stage
                + " gen=" + resumeGeneration + " pid=" + android.os.Process.myPid() + " status=" + value);
    }

    private void attachTrace(String value) {
        if (!value.equals(previousAttachTrace)) {
            previousAttachTrace = value;
            trace("attach", value);
        }
    }

    private void traceHostIdentity(String state) {
        if (state.equals(previousHostIdentity)) return;
        previousHostIdentity = state;
        trace("host_identity", state);
    }

    private static String privateUiBlock(Activity activity) {
        KeyguardManager keyguard = activity.getSystemService(KeyguardManager.class);
        if (keyguard == null) return "keyguard_unknown";
        if (keyguard.isKeyguardLocked() || keyguard.isDeviceLocked()) return "keyguard_locked";
        Intent launch = activity.getIntent();
        String action = launch == null ? null : launch.getAction();
        if (MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE.equals(action)
                || MediaStore.ACTION_IMAGE_CAPTURE_SECURE.equals(action)) return "secure_intent";
        return null;
    }

    private static boolean lockCamera(Activity activity, String block) {
        if (block == null || "keyguard_unknown".equals(block)) return false;
        Intent launch = activity.getIntent();
        String action = launch == null ? null : launch.getAction();
        return MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE.equals(action)
                || MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA.equals(action);
    }

    private void disablePersonalUi(Activity activity) {
        if (pilot) DiagnosticManifest.session(resumeGeneration, DiagnosticManifest.Dock.INACTIVE);
        if (pilot) CameraDiagnosticsCenter.close(activity);
        controlsEnabled = false;
        cancelRootLayout();
        CameraUiOptions.nativeShortcutEnabled(false);
        org.phoenixpersonal.gr.capture.AddonPhotoCopy.configure(false, 1);
        NativeControlMotion.clear(activity);
        if (boundDock != null) boundDock.unbind(); else NativePaletteEntry.detach(activity);
        boundDock = null;
        CameraPaletteHost.detach(activity);
        boundHost = null;
    }

    private void attachControls(Activity activity, AttachEvent event) {
        View root = boundHost == null ? null : NativePaletteEntry.cameraRoot(activity);
        boolean sameDock = boundDock != null && root != null && boundDock.getParent() == root;
        if (event == AttachEvent.GEOMETRY || event == AttachEvent.LAYOUT) {
            // Stable geometry and placeholder layouts do not need a Keyguard binder call.
            if (sameDock || boundHost != null && boundDock == null && (root == null || root == rejectedRoot)) return;
        }
        if (pilot) {
            String block = privateUiBlock(activity);
            boolean restricted = lockCamera(activity, block);
            if (block != null) {
                if (CameraUiOptions.diagnosticsEnabled())
                    traceHostIdentity(CameraPaletteHost.attachmentIdentity(activity) + " observation=policy_check");
                trace("privacy", block);
                if (!restricted) {
                    disablePersonalUi(activity);
                    return;
                }
            }
            if (restricted != temporary) {
                if (boundDock != null) boundDock.unbind();
                CameraPaletteHost.detach(activity);
                boundHost = null;
                boundDock = null;
                sameDock = false;
                hostAttempts = 0;
                temporary = restricted;
                event = AttachEvent.RESUME;
            }
            if (event == AttachEvent.RESUME && activeOptions != null) {
                // The native shortcut and per-shot capture checks have their own owners.
                boolean cameraPackage = "com.android.camera".equals(activity.getPackageName());
                boolean personal = cameraPackage && !temporary;
                CameraUiOptions.nativeShortcutEnabled(personal);
                // A locked session may only color the new OEM payload. No second MediaStore item.
                boolean direct = cameraPackage && activeOptions.motionOutput == CameraUiOptions.MOTION_DIRECT;
                org.phoenixpersonal.gr.capture.AddonPhotoCopy.configure(personal && activeOptions.saveCopy, activeOptions.copyQuality,
                        personal || direct ? activeOptions.motionOutput : CameraUiOptions.MOTION_OFF, activeOptions.steadyMotion);
                DiagnosticManifest.copyChecked(org.phoenixpersonal.gr.capture.AddonPhotoCopy.qualityAtShutter());
            }
        }
        if (sameDock) {
            if (event == AttachEvent.RESUME) applyDockOptions(activity, boundDock);
            return;
        }
        boolean first = event == AttachEvent.RESUME;
        if (boundHost == null) {
            // After two unsuccessful binds, a real OEM setup may only reuse the exact cached identity.
            boolean cachedOnly = hostAttempts >= 2;
            if (!cachedOnly) hostAttempts++;
            boundHost = CameraPaletteHost.attach(activity, pilot, cachedOnly, pilot && CameraUiOptions.diagnosticsEnabled()
                    ? reason -> traceHostIdentity(reason + " observation=rejected") : null, temporary);
            if (boundHost == null) {
                if (!cachedOnly) attachTrace(hostAttempts == 1 ? "host_wait_setup" : "host_unavailable");
                return;
            }
            boundHost.setExclusiveFilterPolicy(pilot);
            root = NativePaletteEntry.cameraRoot(activity);
            first = true;
        }
        if (boundDock != null) {
            boundDock.unbind();
            boundDock = null;
            boundHost.setDock(null);
            if (pilot) DiagnosticManifest.dockDetached();
            first = true;
        }
        if (root == null) {
            attachTrace("root_missing");
            if (first) awaitRootLayout(activity);
            return;
        }
        cancelRootLayout();
        if (rejectedRoot == root) return;
        PaletteDock dock = NativePaletteEntry.attach(activity, boundHost, pilot);
        if (dock == null) {
            rejectedRoot = root;
            attachTrace("root_or_geometry_incompatible");
            return;
        }
        rejectedRoot = null;
        boundDock = dock;
        if (pilot && !temporary) dock.setSettingsAction(() -> {
            if (resumed == activity && boundDock == dock && !temporary && privateUiBlock(activity) == null)
                CameraUiOptions.open(activity);
        });
        if (!temporary) dock.setQualityAction(() -> AdvancedQuality.show(activity,
                personalPhotoSave ? CameraJpegCapture.OUTPUT_JPEG_QUALITY : 0));
        if (pilot && !temporary && CameraDiagnosticsCenter.cameraAvailable())
            dock.setDiagnosticsAction(() -> CameraDiagnosticsCenter.open(activity, null));
        applyDockOptions(activity, dock);
        boundHost.setDock(dock);
        attachTrace("dock_bound");
    }

    private void applyDockOptions(Activity activity, PaletteDock dock) {
        CameraUiOptions options = activeOptions;
        if (options == null) return;
        dock.setStyleLayout(options.partitioned, options.shutterPosition);
        NativePaletteEntry.setOrdinaryLayout(activity, options.partitioned);
        dock.setInteractionOptions(options.refreshRate, options.padHaptics);
        dock.setTrackMaterial(options.trackMaterial, options.trackDepth);
        dock.setSurfaceMaterial(options.localGlass);
        org.phoenixpersonal.gr.palette.PaletteModeIndicator.configure(activity, options.localGlass, options.trackDepth);
        NativeControlMotion.configure(activity, options.controlMotion, options.modeHaptics, options.lensHaptics, options.evHaptics);
        if (pilot) DiagnosticManifest.dockConfigured(options);
    }

    private void awaitRootLayout(Activity activity) {
        if (rootListener != null) return;
        int generation = resumeGeneration;
        rootDecor = activity.getWindow().getDecorView();
        rootObserver = rootDecor.getViewTreeObserver();
        rootProbe = () -> {
            if (resumed != activity || generation != resumeGeneration || !controlsEnabled) return;
            attachControls(activity, AttachEvent.LAYOUT);
            if (boundDock != null) refresh(activity, null);
        };
        // Placeholder layouts can arrive before the camera root. Coalesce bursts of actual layouts.
        // OEM mode/geometry events still work after this short listener has expired.
        rootListener = () -> {
            if (rootProbe != null && !main.hasCallbacks(rootProbe)) main.postDelayed(rootProbe, 80);
        };
        rootTimeout = () -> {
            rootProbe.run();
            cancelRootLayout();
        };
        rootObserver.addOnGlobalLayoutListener(rootListener);
        main.postDelayed(rootTimeout, 3000);
    }

    private void cancelRootLayout() {
        if (rootProbe != null) main.removeCallbacks(rootProbe);
        if (rootTimeout != null) main.removeCallbacks(rootTimeout);
        if (rootObserver != null) {
            ViewTreeObserver live = rootObserver.isAlive() ? rootObserver : rootDecor.getViewTreeObserver();
            live.removeOnGlobalLayoutListener(rootListener);
        }
        rootListener = null;
        rootObserver = null;
        rootDecor = null;
        rootProbe = null;
        rootTimeout = null;
    }

    @Override public void onActivityPaused(Activity activity) {
        if (resumed != activity) return;
        if (pilot) DiagnosticManifest.session(resumeGeneration, DiagnosticManifest.Dock.PAUSED);
        if (pilot) CameraDiagnosticsCenter.close(activity);
        trace("pause", "released");
        if (pilot) CameraDiagnostics.paused(activity);
        if (pilot) CameraUiOptions.setDiagnosticsEnabled(false);
        resumed = null;
        controlsEnabled = false;
        if (optionsObserver != null) {
            activity.getContentResolver().unregisterContentObserver(optionsObserver);
            optionsObserver = null;
        }
        cancelRootLayout();
        if (configRetry != null) main.removeCallbacks(configRetry);
        configRetry = null;
        hostAttempts = 0;
        previousMode = Integer.MIN_VALUE;
        rejectedRoot = null;
        previousAttachTrace = null;
        previousHostIdentity = null;
        activeOptions = null;
        lastCameraId = -1;
        lastModule = null;
        if (pilot) {
            CameraUiOptions.nativeShortcutEnabled(false);
            NativeControlMotion.clear(activity);
        }
        if (temporary) CameraPaletteHost.detach(activity);
        else CameraPaletteHost.suspend(activity);
        activeLens = Selection.UNAVAILABLE;
        if (boundDock != null) boundDock.unbind();
        boundDock = null;
        if (boundHost != null) boundHost.setDock(null);
        boundHost = null;
    }

    @Override public void onActivityDestroyed(Activity activity) {
        if (camera.isInstance(activity)) {
            if (resumed == activity) onActivityPaused(activity);
            NativePaletteEntry.detach(activity);
            CameraPaletteHost.detach(activity);
        }
    }

    @Override public void onActivityCreated(Activity activity, Bundle state) {
        if (pilot && camera.isInstance(activity)) {
            CameraPaletteHost.restoreDocumentState(activity, state);
            CameraDiagnosticsCenter.restore(activity, state);
        }
    }
    @Override public void onActivityStarted(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) {}
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {
        if (pilot && camera.isInstance(activity)) {
            CameraPaletteHost.saveDocumentState(activity, state);
            CameraDiagnosticsCenter.save(activity, state);
        }
    }
}
