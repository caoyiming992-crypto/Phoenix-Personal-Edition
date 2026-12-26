package org.phoenixpersonal.gr.palette;

import android.app.Activity;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Camera-local options and artwork transforms. Native control bounds and listeners stay intact. */
public final class NativeControlMotion {
    public enum Cue { MODE, LENS, EV }
    private static final WeakHashMap<View, Options> WINDOWS = new WeakHashMap<>();
    // The camera module can deliver EV changes outside the UI thread.
    private static final Map<Activity, Options> MODULES = Collections.synchronizedMap(new WeakHashMap<>());
    private static final WeakHashMap<View, WeakReference<Ink>> INKS = new WeakHashMap<>();
    private static final WeakHashMap<Activity, PreviewSwipe> SWIPES = new WeakHashMap<>();
    private static final int[] ORIGIN = new int[2];

    private NativeControlMotion() {}

    private static final class Options {
        final boolean motion, mode, lens, ev;
        Options(boolean motion, boolean mode, boolean lens, boolean ev) {
            this.motion = motion;
            this.mode = mode;
            this.lens = lens;
            this.ev = ev;
        }
    }

    public static void configure(Activity camera, boolean motion, boolean mode, boolean lens, boolean ev) {
        View window = camera.getWindow().getDecorView();
        Options options = new Options(motion, mode, lens, ev);
        WINDOWS.put(window, options);
        MODULES.put(camera, options);
        if (!motion) reset(window);
    }

    public static void clear(Activity camera) {
        View window = camera.getWindow().getDecorView();
        WINDOWS.remove(window);
        MODULES.remove(camera);
        SWIPES.remove(camera);
        reset(window);
    }

    private static void reset(View window) {
        for (WeakReference<Ink> ref : INKS.values()) {
            Ink ink = ref.get();
            if (ink != null && ink.view.getRootView() == window) ink.spring.jumpTo(false);
        }
    }

    public static boolean muted(View view, Cue cue) {
        return muted(WINDOWS.get(view.getRootView()), cue);
    }

    public static boolean muted(Activity camera, Cue cue) {
        return muted(MODULES.get(camera), cue);
    }

    private static boolean muted(Options o, Cue cue) {
        return o != null && !(cue == Cue.MODE ? o.mode : cue == Cue.LENS ? o.lens : o.ev);
    }

    static boolean modeAnimationEnabled(View view) {
        Options o = WINDOWS.get(view.getRootView());
        return o == null || o.motion;
    }

    public static boolean controlEnabled(View view) {
        Options o = WINDOWS.get(view.getRootView());
        return o != null && o.motion;
    }

    public static boolean mounted(View view) {
        return view.isAttachedToWindow() && WINDOWS.containsKey(view.getRootView());
    }

    private static final class Ink implements View.OnAttachStateChangeListener {
        final View view;
        final PaletteMotion spring;
        float progress, x, y, contraction;
        boolean pulse;
        Ink(View view, boolean shutter) {
            this.view = view;
            spring = new PaletteMotion(view, 0, 1, shutter ? 72 : PaletteSpring.DEFAULT_FREQUENCY, this::update);
            view.addOnAttachStateChangeListener(this);
        }
        void update(float amount, boolean settled) {
            progress = amount;
            view.invalidate();
            if (pulse && amount >= .65f) {
                pulse = false;
                spring.setOpen(false);
            }
        }
        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) {
            spring.dispose();
            view.removeOnAttachStateChangeListener(this);
            INKS.remove(view);
        }
    }

    private static Ink ink(View view, boolean create, boolean shutter) {
        WeakReference<Ink> reference = INKS.get(view);
        Ink ink = reference == null ? null : reference.get();
        if (ink == null && !create) return null;
        Options o = WINDOWS.get(view.getRootView());
        if (ink == null && create && o != null && o.motion && view.isAttachedToWindow()) {
            ink = new Ink(view, shutter);
            INKS.put(view, new WeakReference<>(ink));
        }
        return o != null && o.motion ? ink : null;
    }

    public static void press(View view, int action, boolean accepted, float contraction) {
        press(view, action, accepted, contraction, false);
    }

    public static void pressShutter(View view, int action, boolean accepted) {
        press(view, action, accepted, .075f, true);
    }

    private static void press(View view, int action, boolean accepted, float contraction, boolean shutter) {
        boolean down = action == MotionEvent.ACTION_DOWN;
        if (!down && action != MotionEvent.ACTION_CANCEL && action != MotionEvent.ACTION_UP) return;
        Ink ink = ink(view, down && accepted, shutter);
        if (ink == null) return;
        ink.x = view.getWidth() * .5f;
        ink.y = view.getHeight() * .5f;
        ink.contraction = contraction;
        ink.pulse = false;
        ink.spring.setOpen(down && accepted);
    }

    public static void exposureStep(View view, float focusX, float focusY) {
        Ink ink = ink(view, true, false);
        if (ink == null) return;
        ink.x = focusX;
        ink.y = focusY;
        ink.contraction = -.045f;
        ink.pulse = true;
        ink.spring.setOpen(true);
    }

    /** Balance with Canvas.restoreToCount after the original draw, including exceptional returns. */
    public static int beforeDraw(View view, Canvas canvas) {
        Ink ink = ink(view, false, false);
        if (ink == null || ink.progress == 0) return 0;
        int saved = canvas.save();
        float scale = 1 - ink.contraction * ink.progress;
        canvas.scale(scale, scale, ink.x, ink.y);
        return saved;
    }

    public static void observePreview(Activity camera, MotionEvent event) {
        long id = event.getDownTime();
        int action = event.getActionMasked();
        PreviewSwipe swipe = SWIPES.get(camera);
        PaletteDock dock = PaletteDock.find(camera);
        if (action == MotionEvent.ACTION_DOWN) {
            if (dock == null || !dock.previewSwipeEnabled()) {
                SWIPES.remove(camera);
                return;
            }
            if (swipe == null) SWIPES.put(camera, swipe = new PreviewSwipe());
            else if (!swipe.matches(id)) dock.finishPreviewSwipe(0);
            dock.getLocationOnScreen(ORIGIN);
            boolean hit = dock.acceptsPreviewSwipe(event.getRawX() - ORIGIN[0], event.getRawY() - ORIGIN[1])
                    && dock.geometry().canGiveHapticFeedback();
            swipe.down(id, event.getRawX(), event.getRawY(), ViewConfiguration.get(camera).getScaledTouchSlop(), hit);
        } else if (swipe != null && swipe.matches(id)) {
            if (event.getPointerCount() != 1 || action == MotionEvent.ACTION_CANCEL
                    || dock == null || !dock.previewSwipeEnabled()) {
                swipe.cancel(id);
                if (dock != null) dock.finishPreviewSwipe(0);
            } else if (action == MotionEvent.ACTION_MOVE) {
                swipe.move(id, event.getEventTime(), event.getRawX(), event.getRawY());
                if (swipe.tracking(id)) dock.followPreviewSwipe(swipe.progress(id, dock.getWidth()));
            } else if (action == MotionEvent.ACTION_UP) {
                int step = swipe.up(id, event.getEventTime(), event.getRawX(), event.getRawY(), dock.getWidth());
                dock.finishPreviewSwipe(step != 0 && dock.geometry().canGiveHapticFeedback() ? step : 0);
            }
        }
    }

    public static void noteTouch(Activity camera, int action) {
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) return;
        PaletteDock dock = PaletteDock.find(camera);
        if (dock != null) dock.notePreviewTouch(action);
    }

    public static boolean ownsPreviewScroll(Activity camera, MotionEvent event) {
        PreviewSwipe swipe = SWIPES.get(camera);
        if (swipe == null || event.getPointerCount() != 1 || !swipe.scroll(event.getDownTime())) return false;
        PaletteDock dock = PaletteDock.find(camera);
        if (dock != null && swipe.tracking(event.getDownTime())) {
            dock.followPreviewSwipe(swipe.progress(event.getDownTime(), dock.getWidth()));
        }
        return true;
    }

    public static void nativeExposureConsumed(Activity camera, long downTime) {
        PreviewSwipe swipe = SWIPES.get(camera);
        if (swipe != null && swipe.tracking(downTime)) {
            PaletteDock dock = PaletteDock.find(camera);
            if (dock != null) dock.finishPreviewSwipe(0);
        }
        if (swipe != null) swipe.cancel(downTime);
    }
}
