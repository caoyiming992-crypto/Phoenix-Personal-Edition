package org.phoenixpersonal.gr.xposed;

import android.graphics.Bitmap;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Method;
import java.util.List;
import org.phoenixpersonal.gr.capture.CandyPalettePreview;

/** Direct scoped adapter for the same callbacks as the full Camera renderer patch. */
final class LiveCandyHooks {
    private static final String EFFECT = "com.xiaomi.camera.effect.EffectController";
    private static final String RENDERER = "Cu.i";
    private static final String CANDY = "com.xiaomi.milab.filtersdk.CandySDK";

    private LiveCandyHooks() {}

    static void install(ClassLoader loader, List<XC_MethodHook.Unhook> registrations)
            throws ReflectiveOperationException {
        Class<?> engine = Class.forName("ru.k", false, loader);
        Class<?> stage = Class.forName("ru.l", false, loader);
        Method effect = LiveCameraHooks.nativeMethod(loader, EFFECT, "b", void.class, engine);
        Method graph = LiveCameraHooks.nativeMethod(loader, EFFECT, "h0", void.class, engine);
        Method selected = LiveCameraHooks.nativeMethod(loader, EFFECT, "b0", void.class, int.class, int.class);
        Method render = LiveCameraHooks.nativeMethod(loader, RENDERER, "e", int.class, stage);
        Method dispose = LiveCameraHooks.nativeMethod(loader, RENDERER, "d", void.class);
        Method configure = LiveCameraHooks.nativeMethod(loader, CANDY, "a", void.class, String.class);
        Method image = LiveCameraHooks.nativeMethod(loader, CANDY, "g", void.class, Bitmap.class);
        Method update = LiveCameraHooks.nativeMethod(loader, CANDY, "i", void.class, String.class);
        if (!CandyPalettePreview.install(loader)) throw new ReflectiveOperationException("Frozen Candy ABI did not bind");
        XC_MethodHook bound = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam args) {
                if (!args.hasThrowable()) CandyPalettePreview.afterEffect(args.thisObject, args.args[0]);
            }
        };
        registrations.add(XposedBridge.hookMethod(effect, bound));
        registrations.add(XposedBridge.hookMethod(graph, bound));
        registrations.add(XposedBridge.hookMethod(selected, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam args) {
                if (!args.hasThrowable()) CandyPalettePreview.afterSelection(args.thisObject);
            }
        }));
        registrations.add(XposedBridge.hookMethod(render, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam args) {
                Integer texture = CandyPalettePreview.beforeRender(args.thisObject, args.args[0]);
                if (texture != null) args.setResult(texture);
            }

            @Override protected void afterHookedMethod(MethodHookParam args) {
                CandyPalettePreview.afterRender();
            }
        }));
        registrations.add(XposedBridge.hookMethod(dispose, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam args) {
                CandyPalettePreview.onRendererDetach(args.thisObject);
            }
        }));
        registrations.add(XposedBridge.hookMethod(configure, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam args) {
                args.args[0] = CandyPalettePreview.configure(args.thisObject, (String) args.args[0]);
            }
        }));
        registrations.add(XposedBridge.hookMethod(image, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam args) {
                if (CandyPalettePreview.replaceAtlas(args.thisObject)) args.setResult(null);
            }
        }));
        registrations.add(XposedBridge.hookMethod(update, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam args) {
                args.args[0] = CandyPalettePreview.update(args.thisObject, (String) args.args[0]);
            }
            @Override protected void afterHookedMethod(MethodHookParam args) {
                CandyPalettePreview.afterUpdate(args.thisObject, !args.hasThrowable());
            }
        }));
        try {
            Method nativeUpdate = LiveCameraHooks.nativeMethod(loader, CANDY, "updatePipeline", boolean.class, long.class, String.class);
            registrations.add(XposedBridge.hookMethod(nativeUpdate, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam args) {
                    CandyPalettePreview.afterNativeUpdate((Long) args.args[0], (String) args.args[1],
                            !args.hasThrowable() && Boolean.TRUE.equals(args.getResult()));
                }
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            android.util.Log.w(CameraLoadEntry.PILOT_TAG, "Candy native confirmation unavailable; original save only", unavailable);
        }
    }
}
