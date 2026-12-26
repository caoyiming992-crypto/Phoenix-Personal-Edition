package org.phoenixpersonal.gr.xposed;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.phoenixpersonal.gr.palette.NativeControlMotion;
import org.phoenixpersonal.gr.palette.NativeControlMotion.Cue;
import org.phoenixpersonal.gr.palette.NativeZoomArt;
import org.phoenixpersonal.gr.palette.NativeWheelPaint;
import org.phoenixpersonal.gr.palette.PaletteModeIndicator;

/** Frozen camera ABI. Register each optional feature atomically, leaving the base input bridge intact. */
final class NativeControlHooks {
    private static final String UI = "com.android.camera.ui.";
    private static final Class<?>[] SCROLL = {MotionEvent.class, MotionEvent.class, float.class, float.class};
    private final ClassLoader loader;
    private final ThreadLocal<ArrayDeque<Activity>> cameras;
    private final List<XC_MethodHook.Unhook> group = new ArrayList<>();
    private final List<XC_MethodHook.Unhook> registered;

    private NativeControlHooks(ClassLoader loader, ThreadLocal<ArrayDeque<Activity>> cameras,
                               List<XC_MethodHook.Unhook> registered) {
        this.loader = loader;
        this.cameras = cameras;
        this.registered = registered;
    }

    static void install(ClassLoader loader, ThreadLocal<ArrayDeque<Activity>> cameras,
                        List<XC_MethodHook.Unhook> registered) {
        NativeControlHooks h = new NativeControlHooks(loader, cameras, registered);
        h.optional("preview scroll", h::preview);
        h.optional("shutter artwork", () -> h.pressArt(UI + "CameraSnapView", "onTouchEvent", NativeControlMotion::pressShutter));
        h.optional("zoom artwork", () -> h.pressArt(UI + "zoom.ZoomRatioToggleView", "dispatchTouchEvent",
                (view, action, accepted) -> NativeControlMotion.press(view, action, accepted, .032f)));
        h.optional("zoom readout", () -> h.zoomReadout(UI+"zoom.ZoomTextImageView"));
        h.optional("modular zoom readout", () -> h.zoomReadout("com.xiaomi.camera.features.zoom.ui.view.toggle.ZoomTextImageView"));
        h.optional("legacy wheel material", () -> h.wheelMask(true));
        h.optional("panel wheel material", () -> h.wheelMask(false));
        h.optional("legacy wheel graduations", () -> h.wheelInk(true));
        h.optional("panel wheel graduations", () -> h.wheelInk(false));
        h.optional("mode strip scroll", () -> h.modeScroll(UI + "ModeSelectView"));
        h.optional("modular mode strip scroll", () -> h.modeScroll("com.xiaomi.camera.main.ui.view.ModeSelectView"));
        h.optional("focus artwork", h::focusArt);
        h.optional("native mode feedback", h::modeFeedback);
        h.optional("native zoom feedback", h::zoomFeedback);
        h.optional("focal length feedback", h::focalLengthFeedback);
        h.optional("native EV feedback", h::evFeedback);
    }

    private interface Install { void run() throws ReflectiveOperationException; }

    private void optional(String name, Install install) {
        try {
            install.run();
            registered.addAll(group);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            for (XC_MethodHook.Unhook hook : group) hook.unhook();
            Log.w("PhoenixPersonal", name + " unavailable", failure);
        } finally {
            group.clear();
        }
    }

    private Method method(String owner, String name, Class<?> result, Class<?>... args)
            throws ReflectiveOperationException {
        return LiveCameraHooks.nativeMethod(loader, owner, name, result, args);
    }

    private void hook(Method method, XC_MethodHook callback) {
        group.add(XposedBridge.hookMethod(method, callback));
    }

    private void preview() throws ReflectiveOperationException {
        hook(method(UI + "FocusView$c", "onScroll", boolean.class, SCROLL), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Activity camera = cameras.get().peek();
                MotionEvent current = (MotionEvent)p.args[1];
                if (!p.hasThrowable() && Boolean.TRUE.equals(p.getResult()) && camera != null && current != null) {
                    NativeControlMotion.nativeExposureConsumed(camera, current.getDownTime());
                }
            }
        });
        hook(method("q8.K0$b", "onScroll", boolean.class, SCROLL), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                Activity camera = cameras.get().peek();
                MotionEvent current = (MotionEvent)p.args[1];
                if (camera != null && current != null && NativeControlMotion.ownsPreviewScroll(camera, current)) {
                    p.setResult(Boolean.TRUE);
                }
            }
        });
    }

    private interface Press { void apply(View view, int action, boolean accepted); }

    private void pressArt(String owner, String input, Press feedback) throws ReflectiveOperationException {
        draw(owner);
        hook(method(owner, input, boolean.class, MotionEvent.class), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable()) feedback.apply((View)p.thisObject,
                        ((MotionEvent)p.args[0]).getActionMasked(), Boolean.TRUE.equals(p.getResult()));
            }
        });
    }

    private void draw(String owner) throws ReflectiveOperationException {
        draw(owner, NativeControlMotion::beforeDraw, null);
    }

    private interface Artwork { int draw(View view, Canvas canvas) throws ReflectiveOperationException; }
    private interface Foreground { void draw(View view, Canvas canvas); }

    private void draw(String owner, Artwork artwork, Foreground foreground) throws ReflectiveOperationException {
        hook(method(owner, "onDraw", void.class, Canvas.class), new XC_MethodHook() {
            private final Map<MethodHookParam, Integer> saves = new IdentityHashMap<>();
            @Override protected void beforeHookedMethod(MethodHookParam p) throws ReflectiveOperationException {
                int save = artwork.draw((View)p.thisObject, (Canvas)p.args[0]);
                if (save != 0) saves.put(p, save);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Integer save = saves.remove(p);
                Canvas canvas = (Canvas)p.args[0];
                if (save != null) canvas.restoreToCount(save);
                if (foreground != null && !p.hasThrowable()) foreground.draw((View)p.thisObject, canvas);
            }
        });
    }

    private void zoomReadout(String label) throws ReflectiveOperationException {
        Method text = method(label, "getCurrentText", String.class);
        Method ratio = method(label, "getZoomRatio", float.class);
        draw(label,(v,canvas) -> {
            // The modular owner writes text, selected state and ratio in different calls.
            // Sample the coherent pair that the native label is about to present.
            if (v.isSelected() && NativeControlMotion.mounted(v))
                NativeZoomArt.changed(v,(String)text.invoke(v),(Float)ratio.invoke(v));
            return NativeZoomArt.draw(v,canvas);
        },NativeZoomArt::finish);
    }

    private void modeScroll(String owner) throws ReflectiveOperationException {
        hook(method(owner,"onScrolled",void.class,int.class,int.class),new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable()) PaletteModeIndicator.nativeScroll((View)p.thisObject,-1);
            }
        });
        hook(method(owner,"onScrollStateChanged",void.class,int.class),new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable()) PaletteModeIndicator.nativeScroll((View)p.thisObject,(Integer)p.args[0]);
            }
        });
    }

    private static final String OLD_WHEEL = "com.android.camera2.compat.theme.custom.mm.zoom.";
    private static final String PANEL = "com.xiaomi.camera.features.zoompanel.ui.view.";

    private void wheelMask(boolean legacy) throws ReflectiveOperationException {
        String name = legacy ? OLD_WHEEL + "HorizontalScaleZoomMaskCoverView" : PANEL + "ZoomPanelMaskView";
        Method draw = method(name,"onDraw",void.class,Canvas.class);
        Class<?> mask = draw.getDeclaringClass();
        Field fill = mask.getField(legacy ? "b" : "a");
        Field vertical = mask.getField(legacy ? "o" : "e");
        Field rise = mask.getField("d");
        if (fill.getType() != Paint.class || rise.getType() != int.class ||
                (legacy ? vertical.getType() != boolean.class : !vertical.getType().isEnum()))
            throw new NoSuchFieldException(name + " mask material");
        Map<View,NativeWheelPaint> states = new WeakHashMap<>();
        XC_MethodHook callback = new XC_MethodHook() {
            private void begin(MethodHookParam p) throws IllegalAccessException {
                View v = (View)p.thisObject;
                if (!mask.isInstance(v) || !NativeControlMotion.mounted(v)) return;
                boolean side = legacy ? vertical.getBoolean(v) : ((Enum<?>)vertical.get(v)).ordinal()==1;
                int depth = rise.getInt(v);
                if (depth <= 0 && legacy) depth = Math.max(1,v.getWidth()/4);
                states.computeIfAbsent(v,k -> new NativeWheelPaint(0)).mask(v,(Paint)fill.get(v),side,depth);
            }
            @Override protected void beforeHookedMethod(MethodHookParam p) throws IllegalAccessException {
                if (!legacy) begin(p);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
                if (legacy && !p.hasThrowable()) begin(p);
                if (!legacy) {
                    NativeWheelPaint state = states.get((View)p.thisObject);
                    if (state != null) state.restore();
                }
            }
        };
        if (!legacy) {
            hook(draw,callback);
            return;
        }
        // The base resets the fill inside onDraw. Only its concrete zoom mask consumes our replacement.
        hook(method(mask.getSuperclass().getName(),"onDraw",void.class,Canvas.class),callback);
        hook(draw,new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                NativeWheelPaint state = states.get((View)p.thisObject);
                if (state != null) state.restore();
            }
        });
    }

    private void wheelInk(boolean legacy) throws ReflectiveOperationException {
        String name = legacy ? OLD_WHEEL+"HorizontalScaleZoomView" : PANEL+"ScaleZoomPanelView";
        Method draw = method(name,"onDraw",void.class,Canvas.class);
        Field adapter = legacy ? draw.getDeclaringClass().getField("a") : null;
        Class<?> holder = legacy ? adapter.getType() : draw.getDeclaringClass();
        String[] names = legacy ? new String[]{"c","e","d","j","k","C0","D0"}
                : new String[]{"i","j","k","m","n"};
        Field[] paints = new Field[names.length];
        for (int i=0;i<names.length;i++) {
            paints[i] = holder.getField(names[i]);
            if (!Paint.class.isAssignableFrom(paints[i].getType())) throw new NoSuchFieldException(names[i]);
        }
        hook(draw,new XC_MethodHook() {
            final Map<View,NativeWheelPaint> states = new WeakHashMap<>();
            @Override protected void beforeHookedMethod(MethodHookParam p) throws IllegalAccessException {
                View v = (View)p.thisObject;
                if (!NativeControlMotion.mounted(v)) return;
                Object owner = legacy ? adapter.get(v) : v;
                if (owner == null) return;
                NativeWheelPaint state = states.computeIfAbsent(v,k -> new NativeWheelPaint(paints.length));
                float density = v.getResources().getDisplayMetrics().density;
                for (int i=0;i<paints.length;i++)
                    state.ink(i,(Paint)paints[i].get(owner),Math.min(i,NativeWheelPaint.LABEL),density);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                NativeWheelPaint state = states.get((View)p.thisObject);
                if (state != null) state.restore();
            }
        });
    }

    private void focusArt() throws ReflectiveOperationException {
        String owner = UI + "FocusView";
        Method index = method(owner, "getCurrentEvItem", int.class);
        Method focusX = method(owner, "getFocusX", int.class), focusY = method(owner, "getFocusY", int.class);
        Method scroll = method(owner + "$c", "onScroll", boolean.class, SCROLL);
        Field field = scroll.getDeclaringClass().getField("a");
        if (field.getType() != index.getDeclaringClass()) throw new NoSuchFieldException("FocusView$c.a");
        draw(owner);
        hook(scroll, new XC_MethodHook() {
            private final Map<MethodHookParam, Integer> before = new IdentityHashMap<>();
            @Override protected void beforeHookedMethod(MethodHookParam p) throws ReflectiveOperationException {
                before.put(p, (Integer)index.invoke(field.get(p.thisObject)));
            }
            @Override protected void afterHookedMethod(MethodHookParam p) throws ReflectiveOperationException {
                Integer previous = before.remove(p);
                if (p.hasThrowable() || !Boolean.TRUE.equals(p.getResult())) return;
                View focus = (View)field.get(p.thisObject);
                if (previous != null && !previous.equals(index.invoke(focus))) {
                    NativeControlMotion.exposureStep(focus, (Integer)focusX.invoke(focus), (Integer)focusY.invoke(focus));
                }
            }
        });
    }

    private void modeFeedback() throws ReflectiveOperationException {
        Method select = method("U4.i", "Yq", boolean.class, int.class, String.class, boolean.class);
        Method activity = select.getDeclaringClass().getMethod("getActivity");
        hook(select, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws ReflectiveOperationException {
                Activity owner = (Activity)activity.invoke(p.thisObject);
                // In this ABI the incoming flag's only read skips performModeSwitch.
                if (owner != null && NativeControlMotion.muted(owner, Cue.MODE)) p.args[2] = true;
            }
        });
    }

    /** Suppress only the terminal OEM pulse during the exact control call. */
    private static final class PulseScope {
        final ThreadLocal<ArrayDeque<Boolean>> stack = new ThreadLocal<>();
        XC_MethodHook owner(OwnerCue selector) {
            return new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) throws ReflectiveOperationException {
                    boolean muted = selector.muted(p.thisObject);
                    ArrayDeque<Boolean> nested = stack.get();
                    if (nested == null) stack.set(nested = new ArrayDeque<>());
                    nested.push(muted);
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    ArrayDeque<Boolean> nested = stack.get();
                    if (nested == null) return;
                    nested.pop();
                    if (nested.isEmpty()) stack.remove();
                }
            };
        }
        XC_MethodHook pulse() {
            return new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    ArrayDeque<Boolean> nested = stack.get();
                    if (nested != null && Boolean.TRUE.equals(nested.peek())) p.setResult(null);
                }
            };
        }
    }
    private interface OwnerCue { boolean muted(Object owner) throws ReflectiveOperationException; }

    private void zoomFeedback() throws ReflectiveOperationException {
        PulseScope zoom = new PulseScope();
        XC_MethodHook source = zoom.owner(v -> NativeControlMotion.muted((View)v, Cue.LENS));
        hook(method(UI + "zoom.ZoomRatioToggleView", "S", void.class,
                int.class, int.class, boolean.class, boolean.class, boolean.class, boolean.class), source);
        hook(method(UI + "HorizontalScopeZoomView", "t", void.class, float.class, int.class), source);
        hook(method("com.android.camera.fragment.zoomring.ZoomRingView", "d", void.class,
                int.class, int.class, boolean.class, boolean.class, boolean.class), source);
        hook(method("Br.e", "p", void.class), zoom.pulse());
    }

    private void focalLengthFeedback() throws ReflectiveOperationException {
        XC_MethodHook pulse = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                Activity camera = cameras.get().peek();
                if (camera != null && NativeControlMotion.muted(camera, Cue.LENS)) p.setResult(null);
            }
        };
        // These methods are the OEM's dedicated light/normal millimetre selection cues.
        hook(method("Br.e", "d", void.class), pulse);
        hook(method("Br.e", "f", void.class), pulse);
    }

    private void evFeedback() throws ReflectiveOperationException {
        Method change = method("com.android.camera.module.r", "onEvChanged", void.class, int.class, int.class);
        Method activity = change.getDeclaringClass().getMethod("getActivity");
        PulseScope exposure = new PulseScope();
        hook(change, exposure.owner(module -> {
            Activity camera = (Activity)activity.invoke(module);
            return camera != null && NativeControlMotion.muted(camera, Cue.EV);
        }));
        hook(method("Br.e", "k", void.class), exposure.pulse());
    }
}
