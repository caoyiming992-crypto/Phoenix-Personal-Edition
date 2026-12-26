package org.phoenixpersonal.gr.xposed;

import android.app.Activity;
import android.app.Application;
import android.graphics.Rect;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.util.Log;
import android.view.Surface;
import java.lang.ref.WeakReference;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.phoenixpersonal.gr.runtime.CameraPaletteRuntime;
import org.phoenixpersonal.gr.palette.CameraDiagnostics;
import org.phoenixpersonal.gr.palette.CameraDiagnostics.Stage;

/** Registers only in the frozen main camera process after the inherited ownership guard. */
public final class LiveCameraHooks {
    private LiveCameraHooks() {}

    static Method nativeMethod(ClassLoader loader, String name, String method, Class<?> result,
                               Class<?>... parameters) throws ReflectiveOperationException {
        Method frozen = Class.forName(name, false, loader).getDeclaredMethod(method, parameters);
        if (frozen.getReturnType() != result) throw new NoSuchMethodException(name + "." + method);
        return frozen;
    }

    static void install(Application app, ClassLoader loader) {
        CameraDiagnostics.beginCamera(app);
        List<XC_MethodHook.Unhook> registered = new ArrayList<>();
        String step = "camera_hooks";
        Log.i(CameraLoadEntry.PILOT_TAG, "camera_hooks enter");
        try {
            Method opened = nativeMethod(loader, CameraPaletteRuntime.MODULE, "onCameraOpened", void.class);
            Method filter = nativeMethod(loader, CameraPaletteRuntime.MODULE, "updateFilter", void.class);
            Method back = nativeMethod(loader, CameraPaletteRuntime.CAMERA, "onBackPressed", void.class);
            XC_MethodHook state = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam args) {
                    if (!args.hasThrowable()) CameraPaletteRuntime.photoChanged(args.thisObject);
                }
            };
            registered.add(XposedBridge.hookMethod(opened, state));
            registered.add(XposedBridge.hookMethod(filter, state));
            registered.add(XposedBridge.hookMethod(back, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam args) {
                    if (CameraPaletteRuntime.consumeBack((Activity) args.thisObject)) args.setResult(null);
                }
            }));
            Log.i(CameraLoadEntry.PILOT_TAG, "camera_hooks pass");
            CameraDiagnostics.record(Stage.HOOK, step, 1);
            step = "candy_hooks";
            Log.i(CameraLoadEntry.PILOT_TAG, "candy_hooks enter");
            LiveCandyHooks.install(loader, registered);
            Log.i(CameraLoadEntry.PILOT_TAG, "candy_hooks pass");
            CameraDiagnostics.record(Stage.HOOK, step, 1);
            step = "touch_hooks";
            Log.i(CameraLoadEntry.PILOT_TAG, "touch_hooks enter");
            NativePaletteTouchHooks.install(loader, registered);
            Log.i(CameraLoadEntry.PILOT_TAG, "touch_hooks pass");
            CameraDiagnostics.record(Stage.HOOK, step, 1);
            step = "lifecycle";
            if (!CameraPaletteRuntime.installPilot(app)) {
                CameraDiagnostics.record(Stage.HOOK, step, 0);
                for (XC_MethodHook.Unhook hook : registered) hook.unhook();
                return;
            }
            StillCopyHooks.install(app, loader);
            installDocumentResult(loader);
            installViewAndLensEvents(loader, state);
            installModeObserver(loader);
            installMotionEvents(loader);
            observeMotionEis(loader);
            CameraDiagnostics.record(Stage.HOOK, "ready", 1);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            CameraDiagnostics.error(Stage.HOOK, step, failure, 0);
            Log.w(CameraLoadEntry.PILOT_TAG, step + " fail", failure);
            for (XC_MethodHook.Unhook hook : registered) hook.unhook();
            XposedBridge.log(failure);
        }
    }

    private static void installDocumentResult(ClassLoader loader) {
        try {
            Method result = nativeMethod(loader, CameraPaletteRuntime.CAMERA, "onActivityResult", void.class,
                    int.class, int.class, android.content.Intent.class);
            XposedBridge.hookMethod(result, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam args) {
                    Activity owner = (Activity) args.thisObject;
                    int request = (Integer) args.args[0], status = (Integer) args.args[1];
                    android.content.Intent data = (android.content.Intent) args.args[2];
                    if (org.phoenixpersonal.gr.palette.CameraDiagnosticsCenter.result(owner, request, status, data)
                            || org.phoenixpersonal.gr.capture.CameraPaletteHost.documentResult(owner, request, status, data))
                        args.setResult(null);
                }
            });
            org.phoenixpersonal.gr.capture.CameraPaletteHost.enableDocumentExchange();
            org.phoenixpersonal.gr.palette.CameraDiagnosticsCenter.enableCameraExport();
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            CameraDiagnostics.error(Stage.HOOK, "document_result", e, 0);
            Log.w(CameraLoadEntry.PILOT_TAG, "Camera recipe document exchange unavailable", e);
        }
    }

    // The OEM switch and its conflict mask can both change without rebuilding Camera2Module.
    private static void installMotionEvents(ClassLoader loader) {
        try {
            Method toggle = nativeMethod(loader, "r2.B", "p", void.class, boolean.class);
            Method conflict = nativeMethod(loader, "r2.B", "q", boolean.class, int.class, boolean.class);
            Method agent = nativeMethod(loader, "r2.B", "onAgentOperation", boolean.class, int.class, String.class);
            XC_MethodHook changed = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam args) {
                    if (!args.hasThrowable() && !Boolean.FALSE.equals(args.getResult()))
                        CameraPaletteRuntime.motionChanged();
                }
            };
            observeGroup(changed, toggle, conflict, agent);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            CameraDiagnostics.error(Stage.HOOK, "motion_events", failure, 0);
            Log.w(CameraLoadEntry.PILOT_TAG, "Motion toggle observer unavailable", failure);
        }
    }

    // Only observe the OEM decision. Calling the getter ourselves can allocate a new recording surface.
    private static void observeMotionEis(ClassLoader loader) {
        try {
            Method surface = nativeMethod(loader, "com.android.camera.features.mode.capture.CaptureModule",
                    "getLivephotoEisSurface", Surface.class);
            Method start = nativeMethod(loader, "j9.D0", "d1", void.class, Surface.class,
                    Class.forName("xm.p", false, loader), android.os.Handler.class);
            XC_MethodHook observer = new XC_MethodHook() {
                private volatile WeakReference<Surface> pending = new WeakReference<>(null);

                @Override protected void afterHookedMethod(MethodHookParam args) {
                    if (surface.equals(args.method)) {
                        Surface target = args.hasThrowable() ? null : (Surface) args.getResult();
                        pending = new WeakReference<>(target);
                        CameraDiagnostics.record(Stage.MOTION, args.hasThrowable() ? "eis_error"
                                : target == null ? "eis_no_surface" : "eis_surface");
                    } else if (!args.hasThrowable() && args.args[0] != null && args.args[0] == pending.get()) {
                        CameraDiagnostics.record(Stage.MOTION, "eis_start_target");
                    }
                }
            };
            observeGroup(observer, surface, start);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            CameraDiagnostics.error(Stage.HOOK, "motion_eis", failure, 0);
            Log.w(CameraLoadEntry.PILOT_TAG, "Motion EIS observer unavailable", failure);
        }
    }

    private static void observeGroup(XC_MethodHook observer, Method... events) {
        List<XC_MethodHook.Unhook> installed = new ArrayList<>(events.length);
        try {
            for (Method event : events) installed.add(XposedBridge.hookMethod(event, observer));
        } catch (LinkageError | RuntimeException failure) {
            for (XC_MethodHook.Unhook hook : installed) hook.unhook();
            throw failure;
        }
    }

    private static void installModeObserver(ClassLoader loader) {
        try {
            Method setup = nativeMethod(loader, CameraPaletteRuntime.CAMERA, "ur", void.class,
                    Class.forName(CameraPaletteRuntime.CAMERA, false, loader),
                    Class.forName("t6.h", false, loader));
            XposedBridge.hookMethod(setup, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam args) {
                    if (!args.hasThrowable()) CameraPaletteRuntime.modeSetupCompleted((Activity) args.args[0]);
                }
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            CameraDiagnostics.error(Stage.HOOK, "mode_setup", failure, 0);
            Log.w(CameraLoadEntry.PILOT_TAG, "OEM mode setup observer unavailable", failure);
        }
    }

    private static void installViewAndLensEvents(ClassLoader loader, XC_MethodHook state) {
        List<XC_MethodHook.Unhook> registered = new ArrayList<>();
        try {
            Method geometry = nativeMethod(loader, CameraPaletteRuntime.BASE_MODULE, "setRectAndUIStyle",
                    void.class, Rect.class, Rect.class, int.class);
            Method optics = nativeMethod(loader, CameraPaletteRuntime.BASE_MODULE, "onSATMasterIdChanged",
                    void.class, int.class);
            Method result = nativeMethod(loader, "j9.D0$k", "onCaptureCompleted", void.class,
                    CameraCaptureSession.class, CaptureRequest.class, TotalCaptureResult.class);
            registered.add(XposedBridge.hookMethod(geometry, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam args) {
                    if (!args.hasThrowable()) CameraPaletteRuntime.previewGeometryChanged(args.thisObject);
                }
            }));
            registered.add(XposedBridge.hookMethod(optics, state));
            registered.add(XposedBridge.hookMethod(result, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam args) {
                    CameraPaletteRuntime.previewResult((CameraCaptureSession) args.args[0],
                            (TotalCaptureResult) args.args[2]);
                }
            }));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            CameraDiagnostics.error(Stage.HOOK, "view_lens", failure, 0);
            for (XC_MethodHook.Unhook hook : registered) hook.unhook();
            XposedBridge.log(failure);
        }
    }
}
