package org.phoenixpersonal.gr.xposed;

import android.app.Activity;
import android.view.MotionEvent;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.phoenixpersonal.gr.palette.NativeControlMotion;
import org.phoenixpersonal.gr.palette.NativePaletteEntry;

/** Addon equivalent of Full's two native preview input bridges. */
public final class NativePaletteTouchHooks {
    private NativePaletteTouchHooks() {}

    public static void install(ClassLoader loader, List<XC_MethodHook.Unhook> registered) throws ReflectiveOperationException {
        Class<?> camera = Class.forName("com.android.camera.Camera", false, loader);
        Class<?> recognizer = Class.forName("q8.K0", false, loader);
        Class<?> exposure = Class.forName("com.android.camera.fragment.h0", false, loader);
        Method dispatch = camera.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
        Method gesture = recognizer.getDeclaredMethod("d", MotionEvent.class);
        Method focus = exposure.getDeclaredMethod("c9", MotionEvent.class);
        ThreadLocal<ArrayDeque<Activity>> context = ThreadLocal.withInitial(ArrayDeque::new);
        registered.add(XposedBridge.hookMethod(dispatch, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Activity camera = (Activity)param.thisObject;
                context.get().push(camera);
                NativeControlMotion.noteTouch(camera, ((MotionEvent)param.args[0]).getActionMasked());
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                ArrayDeque<Activity> active = context.get();
                active.pop();
                if (active.isEmpty()) context.remove();
            }
        }));
        registered.add(XposedBridge.hookMethod(gesture, new Input(context, false)));
        registered.add(XposedBridge.hookMethod(focus, new Input(context, true)));
        NativeControlHooks.install(loader, context, registered);
    }

    private static final class Input extends XC_MethodHook {
        private final ThreadLocal<ArrayDeque<Activity>> context;
        private final boolean exposure;
        private final Map<MethodHookParam, MotionEvent> originals = new IdentityHashMap<>();

        Input(ThreadLocal<ArrayDeque<Activity>> context, boolean exposure) {
            this.context = context;
            this.exposure = exposure;
        }

        @Override protected void beforeHookedMethod(MethodHookParam param) {
            Activity camera = context.get().peek();
            if (camera == null) return;
            MotionEvent original = (MotionEvent) param.args[0];
            if (!exposure) NativeControlMotion.observePreview(camera, original);
            MotionEvent mapped = exposure ? NativePaletteEntry.mapExposure(camera, original)
                    : NativePaletteEntry.mapGesture(camera, original);
            if (mapped == null) param.setResult(Boolean.FALSE);
            else if (mapped != original) {
                originals.put(param, original);
                param.args[0] = mapped;
            }
        }

        @Override protected void afterHookedMethod(MethodHookParam param) {
            MotionEvent original = originals.remove(param);
            if (original == null) return;
            MotionEvent mapped = (MotionEvent) param.args[0];
            param.args[0] = original;
            NativePaletteEntry.recycleGesture(original, mapped);
        }
    }
}
