package org.phoenixpersonal.gr.xposed;

import android.app.Application;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/** Binds only the scoped, frozen Phoenix Camera build. */
public final class CameraLoadEntry implements IXposedHookLoadPackage {
    static final String CAMERA = "com.android.camera";
    static final String FULL_OWNER = "org.phoenixpersonal.gr.PE02_R1_NATIVE_CAPTURE";
    static final long PHOENIX_CODE = 760010300L;
    static final String PHOENIX_VERSION = "Phoenix-1.3.0";
    static final String PILOT_TAG = "PhoenixPilotR1";
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();

    public CameraLoadEntry() {
        Log.i(PILOT_TAG, "dispatch constructed");
    }

    @Override public void handleLoadPackage(LoadPackageParam load) {
        if (load == null || !CAMERA.equals(load.packageName)) return;
        Log.i(PILOT_TAG, "load enter process=" + load.processName
                + " firstApplication=" + load.isFirstApplication);
        String reason = !CAMERA.equals(load.processName) ? "process"
                : !load.isFirstApplication ? "first_application"
                : load.classLoader == null ? "missing_class_loader"
                : !cameraApp(load.appInfo) ? "application_info" : null;
        if (reason != null || !REGISTERED.compareAndSet(false, true)) {
            Log.i(PILOT_TAG, "load reject " + (reason == null ? "already_registered" : reason));
            return;
        }
        Log.i(PILOT_TAG, "load pass");
        try {
            ClassLoader loader = load.classLoader;
            ApplicationInfo scoped = load.appInfo;
            Class<?> app = Class.forName("com.android.camera.CameraAppImpl", false, loader);
            Method onCreate = app.getDeclaredMethod("onCreate");
            if (onCreate.getReturnType() != void.class || !Application.class.isAssignableFrom(app)) {
                Log.i(PILOT_TAG, "application_hook reject onCreate_signature");
                return;
            }
            XposedBridge.hookMethod(onCreate, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable()) {
                        Log.w(PILOT_TAG, "application_callback fail", param.getThrowable());
                        return;
                    }
                    Log.i(PILOT_TAG, "application_callback pass");
                    bind((Application) param.thisObject, scoped, loader);
                }
            });
            Log.i(PILOT_TAG, "application_hook pass");
        } catch (ReflectiveOperationException | LinkageError failure) {
            Log.w(PILOT_TAG, "application_hook fail", failure);
            XposedBridge.log(failure);
        }
    }

    private static void bind(Application app, ApplicationInfo scoped, ClassLoader loader) {
        Log.i(PILOT_TAG, "identity enter");
        try {
            PackageInfo installed = app.getPackageManager().getPackageInfo(CAMERA, PackageManager.GET_META_DATA);
            if (!isTarget(installed, scoped)) return;
            org.phoenixpersonal.gr.DiagnosticBuild.register();
            LiveCameraHooks.install(app, loader);
            FrozenPhotoPorts ports = new FrozenPhotoPorts(loader);
            NativePhotoPanel panel = new NativePhotoPanel(ports);
            org.phoenixpersonal.gr.palette.CameraUiOptions.bindNativeShortcut(panel::setEnabled);
            XposedBridge.hookMethod(ports.viewCreated, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!param.hasThrowable()) panel.attach(param.thisObject, (View) param.args[0]);
                }
            });
        } catch (PackageManager.NameNotFoundException | ReflectiveOperationException | LinkageError failure) {
            Log.w(PILOT_TAG, "bind fail", failure);
            XposedBridge.log(failure);
        }
    }

    static boolean isTarget(PackageInfo installed, ApplicationInfo scoped) {
        ApplicationInfo app = installed.applicationInfo;
        Bundle metadata = app == null ? null : app.metaData;
        String reason = !CAMERA.equals(installed.packageName) || !cameraApp(app) ? "application"
                : !app.sourceDir.equals(scoped.sourceDir) ? "source_dir_mismatch"
                : !PHOENIX_VERSION.equals(installed.versionName) || installed.getLongVersionCode() != PHOENIX_CODE
                        ? "version " + installed.versionName + "/" + installed.getLongVersionCode()
                : metadata != null && metadata.getBoolean(FULL_OWNER, false) ? "full_owner" : null;
        Log.i(PILOT_TAG, reason == null ? "identity pass" : "identity reject " + reason);
        return reason == null;
    }

    private static boolean cameraApp(ApplicationInfo app) {
        return app != null && CAMERA.equals(app.packageName) && CAMERA.equals(app.processName)
                && app.sourceDir != null && !app.sourceDir.isEmpty();
    }
}
