package org.phoenixpersonal.gr.palette;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.os.Build;
import android.os.Looper;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.phoenixpersonal.gr.palette.PaletteLayout.Bounds;
import org.phoenixpersonal.gr.palette.PaletteLayout.CameraPlacement;
import org.phoenixpersonal.gr.palette.PaletteLayout.Frame;
import org.phoenixpersonal.gr.palette.PaletteLayout.PreviewFit;

/** Geometry and gesture adapter for the frozen CameraRootView. */
public final class NativePaletteEntry implements PaletteDock.Geometry {
    private static final int CAMERA_APP_ROOT = 0x7f0b0188;
    private static final int PREVIEW_LAYOUT = 0x7f0b088c;
    private static final int PREVIEW_SURFACE = 0x7f0b088d;
    private static final int SHUTTER = 0x7f0b09b1;
    private static final int GALLERY = 0x7f0b0ac8;
    private static final int FLIP = 0x7f0b0bbc;
    private static final int ALT_FLIP = 0x7f0b018e;
    private static final int LEGACY_TOP_BAR = 0x7f0b0b1c;
    private static final int TOP_BAR = 0x7f0b0b07;
    private static final int MODE_SCROLL = 0x7f0b074b;
    private static final int MODE_LIST = 0x7f0b074c;
    private static final int MODE_ITEM = 0x7f0b0748;
    private static final int MORE_MODE_PANEL = 0x7f0b0764;
    private static final int MORE_MODE_MASK = 0x7f0b0763;
    private static final int ZOOM_BUTTON = 0x7f0b0cf0;
    private static final int LEGACY_ZOOM = 0x7f0b0cf9;
    private static final int ALT_ZOOM = 0x7f0b0cf5;
    private static final int AUXILIARY = 0x7f0b0a66;
    private static final int[] PREVIEW_LAYERS = {
        PREVIEW_SURFACE, 0x7f0b0492, // SurfaceView and its native snapshot cover
        0x7f0b0bb2, 0x7f0b0474, 0x7f0b040c, // v6 overlay branch, modular focus and face
        0x7f0b0bae, 0x7f0b0bb5, 0x7f0b0bb6, 0x7f0b0bb7, // v6 center, level, grid, security line
        0x7f0b01bb, 0x7f0b08d6, 0x7f0b08d7, 0x7f0b097c // modular equivalents
    };
    private static final String CAMERA_ROOT_VIEW = "com.android.camera.ui.CameraRootView";
    private static final String TAG = "PhoenixPaletteUI";
    private static final String VIDEO_START = "com.android.camera.action.start_video_recording";
    private static final String VIDEO_STOP = "com.android.camera.action.stop_video_recording";

    private final FrameLayout root;
    private final Activity camera;
    private final DisplayPort displayPort;
    private final KeyguardManager keyguard;
    private final List<Pose> layers = new ArrayList<>(PREVIEW_LAYERS.length + 1);
    private final SurfaceHolder.Callback surfaceEvents = new SurfaceHolder.Callback() {
        @Override public void surfaceCreated(SurfaceHolder holder) { signalSurface(); }
        @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { signalSurface(); }
        @Override public void surfaceDestroyed(SurfaceHolder holder) { signalSurface(); }
    };
    private final BroadcastReceiver videoEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { signalGeometry(); }
    };
    private final int[] rootScreen = new int[2];
    private final float[] localOrigin = new float[2];
    private final int[] decorScreen = new int[2];
    private final Matrix inverse = new Matrix();
    private final float[] inverseValues = new float[9];
    private final Rect windowFrame = new Rect();
    private View mode;
    private View modeList;
    private int nativeMode = -1;
    private Pose shutterPose;
    private final List<View> chrome = new ArrayList<>();
    private final List<HiddenControl> hiddenChrome = new ArrayList<>();
    private final Rect shutterWindow = new Rect();
    private final Rect ancestorClip = new Rect();
    private final int[] windowOrigin = new int[2];
    private ViewTreeObserver navigationObserver;
    private final ViewTreeObserver.OnGlobalLayoutListener navigationLayout = this::onNavigationLayout;
    private final ViewTreeObserver.OnScrollChangedListener navigationScroll = this::updateNavigation;
    private View styledMode;
    private PaletteModeIndicator modeIndicator;
    private PreviewFit active;
    private PreviewFit ordinary, displayedOrdinary;
    private final PreviewFit transition = new PreviewFit();
    private boolean partitioned;
    private HiddenControl softControl;
    private View softCandidate;
    private SurfaceHolder watchedSurface;
    private Bounds glassSource, glassSurfaceBounds;
    private Runnable invalidator;
    private View moreModesPanel;
    private View moreModesMask;
    private boolean modal;
    private boolean videoReceiverRegistered;
    private final PreviewFit gestureFit = new PreviewFit();
    private long gestureDown = Long.MIN_VALUE;
    private int gestureRootX, gestureRootY;
    private boolean gestureFitted;
    private boolean gestureInside;
    private boolean displayErrorLogged;

    private NativePaletteEntry(Activity camera, FrameLayout root, DisplayPort displayPort) {
        keyguard = camera.getSystemService(KeyguardManager.class);
        this.camera = camera;
        this.root = root;
        this.displayPort = displayPort;
    }

    public static View cameraRoot(Activity camera) {
        return camera.findViewById(CAMERA_APP_ROOT);
    }

    public static PaletteDock attach(Activity camera, PaletteDock.Host host, boolean pilot) {
        if (camera == null || host == null) return null;
        if (pilot) Log.i("PhoenixPilotR1", "attach enter root_id=0x7f0b0188");
        View root = cameraRoot(camera);
        if (!(root instanceof FrameLayout) || !CAMERA_ROOT_VIEW.equals(root.getClass().getName())) {
            if (pilot) Log.i("PhoenixPilotR1", "attach reject root="
                    + (root == null ? "missing" : root.getClass().getName()));
            return null;
        }
        PaletteDock current = PaletteDock.find(camera);
        if (current != null && current.boundTo(host, root)) {
            if (pilot) Log.i("PhoenixPilotR1", "attach pass reused");
            return current;
        }
        if (current != null) current.unbind();
        try {
            PaletteDock dock = PaletteDock.bind(camera, (FrameLayout) root, host,
                    new NativePaletteEntry(camera, (FrameLayout) root, new DisplayPort(camera.getClass().getClassLoader())));
            if (pilot) Log.i("PhoenixPilotR1", dock != null ? "attach pass" : "attach reject dock");
            return dock;
        } catch (ReflectiveOperationException failure) {
            Log.w(pilot ? "PhoenixPilotR1" : TAG, "attach fail: frozen preview geometry", failure);
            return null;
        }
    }

    public static void setOrdinaryLayout(Activity camera, boolean partitioned) {
        PaletteDock dock = PaletteDock.find(camera);
        if (dock == null || !(dock.geometry() instanceof NativePaletteEntry)) return;
        NativePaletteEntry entry = (NativePaletteEntry) dock.geometry();
        entry.partitioned = partitioned;
        dock.invalidateGeometry();
        entry.onNavigationLayout();
    }

    /** Hide only Phoenix's presentation. Native visibility, listeners and enabled flags remain owned by the OEM. */
    private static final class HiddenControl {
        final View view;
        float previousX, hiddenX;
        int accessibility;
        HiddenControl(View view) { this.view = view; }
        void hide(int width) {
            accessibility = view.getImportantForAccessibility();
            moveOutside(width);
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        void moveOutside(int width) {
            previousX = view.getTranslationX();
            hiddenX = previousX + width * 2f + view.getWidth();
            view.setTranslationX(hiddenX);
        }
        void restore() {
            if (view.getTranslationX() == hiddenX) view.setTranslationX(previousX);
            if (view.getImportantForAccessibility() == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
                view.setImportantForAccessibility(accessibility);
        }
    }

    private boolean photoControls() { return nativeMode == 0xa3 || nativeMode == 0xab; }

    private void onNavigationLayout() {
        updateNavigation();
        PaletteDock dock = PaletteDock.find(camera);
        if (active != null || dock == null || !photoControls()) return;
        if (!dock.isShown() && root.isShown() && root.hasWindowFocus()) {
            if (placement() != null) closed();
        }
    }

    private void updateNavigation() {
        if (nativeMode < 0 || active != null || !root.isShown() || !root.hasWindowFocus()) return;
        if (modeList == null || !modeList.isAttachedToWindow()) modeList = view(MODE_LIST);
        styleMode();
    }

    /** Only decorates the frozen module IDs registered by the five OEM mode entries. */
    public static void setNativeMode(Activity camera, int id) {
        PaletteDock dock = PaletteDock.find(camera);
        if (dock == null || !(dock.geometry() instanceof NativePaletteEntry)) return;
        NativePaletteEntry entry = (NativePaletteEntry) dock.geometry();
        int next = id == 0xa7 || id == 0xa2 || id == 0xa3 || id == 0xab || id == 0xba ? id : -1;
        if (entry.nativeMode == next) return;
        entry.restoreMode();
        entry.restorePoses();
        entry.ordinary = null;
        entry.nativeMode = next;
        if (next < 0) {
            entry.modeList = null;
            entry.detachModeStyle();
        }
        entry.updateNavigation();
        dock.invalidateGeometry();
    }

    /** Called by the camera's existing preview rectangle writer, including crop-only changes. */
    public static void geometryChanged(Activity camera) {
        if (camera == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            camera.runOnUiThread(() -> geometryChanged(camera));
            return;
        }
        PaletteDock dock = PaletteDock.find(camera);
        if (dock != null) dock.invalidateGeometry();
    }

    public static boolean consumeBack(Activity camera) {
        PaletteDock dock = PaletteDock.find(camera);
        return dock != null && dock.closeFromBack();
    }

    public static void detach(Activity camera) {
        PaletteDock dock = PaletteDock.find(camera);
        if (dock != null) dock.unbind();
    }

    /**
     * Feed the same inverse transform to native recognizer and focus/AE consumers.
     * The original event and its raw window coordinates remain available to Android dispatch.
     */
    public static MotionEvent mapGesture(Activity camera, MotionEvent event) {
        PaletteDock dock = PaletteDock.find(camera);
        if (dock == null || !(dock.geometry() instanceof NativePaletteEntry)) return event;
        return ((NativePaletteEntry) dock.geometry()).mapGesture(event);
    }

    public static MotionEvent mapExposure(Activity camera, MotionEvent event) {
        MotionEvent mapped = mapGesture(camera, event);
        if (mapped == event || (mapped != null && mapped.getActionMasked() != MotionEvent.ACTION_CANCEL)) return mapped;
        MotionEvent cancel = mapped == null ? MotionEvent.obtain(event) : mapped;
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        // Frozen FocusView clears its drag latch in the outside-display branch.
        cancel.setLocation(-1, -1);
        return cancel;
    }

    public static void recycleGesture(MotionEvent original, MotionEvent mapped) {
        if (mapped != null && mapped != original) mapped.recycle();
    }

    private MotionEvent mapGesture(MotionEvent event) {
        PreviewFit fit = active == null ? displayedOrdinary : active;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && gestureDown != event.getDownTime()) {
            gestureDown = event.getDownTime();
            gestureRootX = rootScreen[0];
            gestureRootY = rootScreen[1];
            gestureFitted = fit != null;
            gestureInside = fit == null || fit.contains(event.getRawX() - gestureRootX, event.getRawY() - gestureRootY);
            if (gestureFitted && gestureInside) gestureFit.set(fit.source, fit.left, fit.top, fit.scale);
        }
        // Native focus and gestures can both see the terminal event. Keep the decision until the next down.
        boolean sameGesture = event.getDownTime() == gestureDown;
        if (sameGesture) {
            if (!gestureInside) return null;
            fit = gestureFitted ? gestureFit : null;
        }
        if (fit == null) return event;
        float unit = 1 / fit.scale;
        float offsetX = event.getRawX() - event.getX() - (sameGesture ? gestureRootX : rootScreen[0]);
        float offsetY = event.getRawY() - event.getY() - (sameGesture ? gestureRootY : rootScreen[1]);
        inverseValues[0] = unit;
        inverseValues[2] = fit.sourceEventX(0, offsetX);
        inverseValues[4] = unit;
        inverseValues[5] = fit.sourceEventY(0, offsetY);
        inverseValues[8] = 1;
        inverse.setValues(inverseValues);
        MotionEvent mapped = MotionEvent.obtain(event);
        mapped.transform(inverse);
        return mapped;
    }

    @Override public void observe(Runnable event) {
        invalidator = event;
        if (navigationObserver != null && navigationObserver.isAlive()) {
            navigationObserver.removeOnGlobalLayoutListener(navigationLayout);
            navigationObserver.removeOnScrollChangedListener(navigationScroll);
        }
        navigationObserver = event == null ? null : root.getViewTreeObserver();
        if (navigationObserver != null) {
            navigationObserver.addOnGlobalLayoutListener(navigationLayout);
            navigationObserver.addOnScrollChangedListener(navigationScroll);
        }
        if (event == null) {
            restoreMode();
            if (videoReceiverRegistered) camera.unregisterReceiver(videoEvents);
            videoReceiverRegistered = false;
            watchSurface(null);
            moreModesPanel = moreModesMask = null;
            modal = false;
            displayPort.clear();
        } else if (Build.VERSION.SDK_INT >= 33 && !videoReceiverRegistered) {
            IntentFilter actions = new IntentFilter(VIDEO_START);
            actions.addAction(VIDEO_STOP);
            camera.registerReceiver(videoEvents, actions, Context.RECEIVER_NOT_EXPORTED);
            videoReceiverRegistered = true;
        }
    }

    @Override public boolean stateChanged(boolean fitted) {
        if (modal != modalShowing()) return true;
        if (fitted) {
            // An OEM animation may rewrite its offset without requesting layout. Keep that offset
            // for restoration and prevent the bound control from showing through the last style frame.
            for (int i = 0; i < hiddenChrome.size(); i++) {
                HiddenControl pose = hiddenChrome.get(i);
                if (pose.view.getTranslationX() != pose.hiddenX) pose.moveOutside(root.getWidth());
            }
            if (softControl != null && softControl.view.getTranslationX() != softControl.hiddenX)
                softControl.moveOutside(camera.getWindow().getDecorView().getWidth());
        }
        return Build.VERSION.SDK_INT < 33 && (fitted || displayPort.wasRecording) && displayPort.recordingChanged();
    }

    @Override public boolean canGiveHapticFeedback() { return displayPort.idleForHaptics(); }

    private boolean modalShowing() { return shown(moreModesPanel) || shown(moreModesMask); }

    private void watchSurface(SurfaceHolder holder) {
        if (holder == watchedSurface) return;
        if (watchedSurface != null) watchedSurface.removeCallback(surfaceEvents);
        watchedSurface = holder;
        if (holder != null) holder.addCallback(surfaceEvents);
    }

    private void signalGeometry() {
        if (invalidator != null) invalidator.run();
    }

    private void signalSurface() {
        glassSource = null;
        PaletteDock dock = PaletteDock.find(camera);
        if (dock != null) dock.forgetPreviewGlass();
        signalGeometry();
    }

    @Override public PreviewSurfaceGlass.Source glassSource() {
        if (glassSource == null || watchedSurface == null || !photoControls()
                || !root.hasWindowFocus() || keyguard == null || keyguard.isKeyguardLocked()
                || !displayPort.idleForHaptics()
                || (camera.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) return null;
        android.view.Surface surface = watchedSurface.getSurface();
        if (surface == null || !surface.isValid()) return null;
        Rect size = watchedSurface.getSurfaceFrame();
        if (size.isEmpty()) return null;
        float sx = (float) size.width() / glassSurfaceBounds.width();
        float sy = (float) size.height() / glassSurfaceBounds.height();
        Rect crop = new Rect(Math.round((glassSource.left - glassSurfaceBounds.left) * sx),
                Math.round((glassSource.top - glassSurfaceBounds.top) * sy),
                Math.round((glassSource.right - glassSurfaceBounds.left) * sx),
                Math.round((glassSource.bottom - glassSurfaceBounds.top) * sy));
        return crop.isEmpty() ? null : new PreviewSurfaceGlass.Source(surface, crop);
    }

    @Override public boolean glassSupported() { return photoControls() && glassSource != null; }

    @Override public CameraPlacement placement() {
        // Measure the camera's own positions. A new frame reapplies the style presentation
        // synchronously, so none of the temporary restore is presented or receives input.
        restoreMode();
        restorePoses();
        ordinary = null;
        layers.clear();
        shutterPose = null;
        chrome.clear();
        View previewHost = view(PREVIEW_LAYOUT);
        View surface = view(PREVIEW_SURFACE);
        SurfaceHolder holder = surface instanceof SurfaceView ? ((SurfaceView) surface).getHolder() : null;
        watchSurface(holder);
        android.view.Surface ownedSurface = holder == null ? null : holder.getSurface();
        modeList = view(MODE_LIST);
        moreModesPanel = view(MORE_MODE_PANEL);
        moreModesMask = view(MORE_MODE_MASK);
        modal = modalShowing();
        if (ownedSurface == null || !surface.isShown() || surface.getParent() != previewHost || !ownedSurface.isValid()
                || modal
                || !root.isShown() || !root.hasWindowFocus()) return null;
        Rect rect = displayRect();
        if (rect == null || rect.isEmpty()
                || !origin(previewHost, previewHost.getTranslationX(), previewHost.getTranslationY())) return null;
        int previewLeft = Math.round(localOrigin[0]);
        int previewTop = Math.round(localOrigin[1]);
        Bounds surfaceBounds = measured(surface);
        if (surfaceBounds == null) return null;
        Bounds source = new Bounds(Math.max(rect.left + previewLeft, surfaceBounds.left),
                Math.max(rect.top + previewTop, surfaceBounds.top),
                Math.min(rect.right + previewLeft, surfaceBounds.right),
                Math.min(rect.bottom + previewTop, surfaceBounds.bottom));
        View top = firstVisible(LEGACY_TOP_BAR, TOP_BAR);
        View flip = firstVisible(FLIP, ALT_FLIP);
        View lens = firstVisible(ZOOM_BUTTON, LEGACY_ZOOM);
        if (lens == null) lens = visible(ALT_ZOOM);
        View auxiliary = visible(AUXILIARY);
        mode = view(MODE_SCROLL);
        Bounds strip = mode != null && mode.isShown() ? measured(mode) : null;
        Bounds safe = safeBounds();
        CameraPlacement result = PaletteLayout.camera(safe, source, measured(top), measured(visible(SHUTTER)),
                measured(visible(GALLERY)), measured(flip), measured(lens), strip, measured(auxiliary),
                root.getResources().getDisplayMetrics().density, root.getResources().getConfiguration().fontScale);
        if (result == null) return null;
        View shutter = visible(SHUTTER);
        View mount = shutter != null && shutter.getParent() instanceof View
                && ((View) shutter.getParent()).getId() == 0x7f0b09ec ? (View) shutter.getParent() : shutter;
        shutterPose = snapshot(mount);
        PaletteDock dock = PaletteDock.find(camera);
        if (!source.equals(glassSource) || !surfaceBounds.equals(glassSurfaceBounds)) {
            if (dock != null) dock.forgetPreviewGlass();
            glassSource = source;
            glassSurfaceBounds = surfaceBounds;
        }
        softCandidate = dock == null ? null : dock.textureControl();
        // Some layouts attach the continuous dial separately from the row of discrete ratios.
        for (View control : new View[]{top, visible(GALLERY), flip, lens, auxiliary,
                visible(0x7f0b0cf3), visible(0x7f0b0bb9)}) {
            if (control != null) chrome.add(control);
        }
        for (int id : PREVIEW_LAYERS) recordLayer(view(id));
        recordLayer(displayPort.shade(camera));
        if (partitioned && photoControls()) ordinary = OrdinaryCameraLayout.partition(source, safe, measured(top),
                measured(lens), strip, measured(shutter), measured(auxiliary), root.getResources().getDisplayMetrics().density);
        return result;
    }

    @Override public void apply(Frame frame) {
        if (frame.visibility > 0) {
            if (softControl != null && softControl.view != softCandidate) restoreSoftControl();
            if (softControl == null && softCandidate != null && softCandidate.isShown()) {
                softControl = new HiddenControl(softCandidate);
                softControl.hide(camera.getWindow().getDecorView().getWidth());
            }
            if (hiddenChrome.isEmpty()) {
                for (View control : chrome) hideChrome(control);
                hideChrome(mode);
            }
        }
        if (shutterPose != null && (nativeMode == 0xa3 || nativeMode == 0xab || nativeMode == -1)) {
            if (canMoveShutter(frame.shutterX, frame.shutterY)) shutterPose.move(frame.shutterX, frame.shutterY);
            else shutterPose.restore();
        }
        displayedOrdinary = null;
        if (ordinary != null) {
            OrdinaryCameraLayout.blend(ordinary, frame.fit, frame.visibility, transition);
            active = transition;
        } else active = frame.fit;
        for (int i = 0; i < layers.size(); i++) layers.get(i).fit(active);
    }

    @Override public PreviewFit displayedPreview(Frame frame) { return active; }

    @Override public PreviewFit glassPreview(Frame frame) {
        return active != null ? active : displayedOrdinary != null ? displayedOrdinary : frame.fit;
    }

    @Override public boolean canMoveShutter(int dx, int dy) {
        if (shutterPose == null) return false;
        View shutter = shutterPose.view;
        // Android dispatch hit-tests each ancestor, even when that ancestor has clipChildren=false.
        shutter.getLocationInWindow(windowOrigin);
        int left = windowOrigin[0] - Math.round(shutter.getTranslationX() - shutterPose.baseX) + dx;
        int top = windowOrigin[1] - Math.round(shutter.getTranslationY() - shutterPose.baseY) + dy;
        shutterWindow.set(left, top, left + shutter.getWidth(), top + shutter.getHeight());
        for (ViewParent node = shutter.getParent(); node instanceof View; node = node.getParent()) {
            View parent = (View) node;
            parent.getLocationInWindow(windowOrigin);
            int x = windowOrigin[0], y = windowOrigin[1];
            if (!parent.getClipBounds(ancestorClip)) ancestorClip.set(0, 0, parent.getWidth(), parent.getHeight());
            else if (!ancestorClip.intersect(0, 0, parent.getWidth(), parent.getHeight())) return false;
            if (parent instanceof ViewGroup && ((ViewGroup)parent).getClipToPadding()) {
                if (!ancestorClip.intersect(parent.getPaddingLeft(), parent.getPaddingTop(),
                        parent.getWidth() - parent.getPaddingRight(), parent.getHeight() - parent.getPaddingBottom())) return false;
            }
            ancestorClip.offset(x, y);
            if (!ancestorClip.contains(shutterWindow)) return false;
            if (parent == root) return true;
        }
        return false;
    }

    private void hideChrome(View control) {
        if (control != null && control.isShown()) {
            HiddenControl pose = new HiddenControl(control);
            pose.hide(root.getWidth());
            hiddenChrome.add(pose);
        }
    }

    @Override public void closed() {
        if (active != null) restorePoses();
        restoreMode();
        if (ordinary != null) {
            for (Pose layer : layers) layer.fit(ordinary);
            displayedOrdinary = ordinary;
        }
        styleMode();
    }

    @Override public void clear() {
        glassSource = null;
        restorePoses();
        ordinary = null;
        restoreMode();
        if (navigationObserver == null || nativeMode < 0) detachModeStyle();
        else updateNavigation();
        layers.clear();
        mode = modeList = null;
    }

    private void recordLayer(View view) {
        if (view == null) return;
        for (int i = layers.size() - 1; i >= 0; i--) {
            Pose layer = layers.get(i);
            if (isWithin(view, layer.view)) return;
            if (isWithin(layer.view, view)) layers.remove(i);
        }
        Pose pose = snapshot(view);
        if (pose != null) layers.add(pose);
    }

    private Pose snapshot(View view) {
        if (view == null || !view.isLaidOut() || !origin(view, view.getTranslationX(), view.getTranslationY())) return null;
        return new Pose(view, localOrigin[0] + view.getPivotX(), localOrigin[1] + view.getPivotY());
    }

    private static boolean isWithin(View child, View parent) {
        if (child == null || parent == null) return false;
        View current = child;
        while (current != parent) {
            if (!(current.getParent() instanceof View)) return false;
            current = (View) current.getParent();
        }
        return true;
    }

    private void restorePoses() {
        active = null;
        displayedOrdinary = null;
        for (int i = 0; i < layers.size(); i++) layers.get(i).restore();
        if (shutterPose != null) shutterPose.restore();
    }

    private void restoreSoftControl() {
        if (softControl != null) softControl.restore();
        softControl = null;
    }

    private void restoreMode() {
        restoreSoftControl();
        while (!hiddenChrome.isEmpty()) hiddenChrome.remove(hiddenChrome.size() - 1).restore();
    }

    private void styleMode() {
        View list = modeList != null && modeList.isShown() ? modeList : null;
        if (list != styledMode) {
            detachModeStyle();
            styledMode = list;
            if (list != null) modeIndicator = PaletteModeIndicator.attach(list, MODE_ITEM);
        }
        if (modeIndicator != null) {
            modeIndicator.previewGlass(PaletteDock.find(camera));
            modeIndicator.update();
        }
    }

    @Override public void invalidateGlassChrome() {
        if (modeIndicator != null) modeIndicator.invalidateSelf();
    }

    private void detachModeStyle() {
        if (modeIndicator != null) modeIndicator.detach();
        modeIndicator = null;
        styledMode = null;
    }

    private Rect displayRect() {
        try {
            return displayPort.current(camera);
        } catch (ReflectiveOperationException failure) {
            if (!displayErrorLogged) {
                displayErrorLogged = true;
                Log.w(TAG, "Native display rect unavailable", failure);
            }
            return null;
        }
    }

    private View firstVisible(int first, int second) {
        View view = visible(first);
        return view != null ? view : visible(second);
    }

    private View visible(int id) {
        View view = view(id);
        return shown(view) ? view : null;
    }

    private static boolean shown(View view) {
        return view != null && view.isShown() && view.getAlpha() > .01f;
    }

    private View view(int id) { return root.findViewById(id); }

    private Bounds measured(View view) {
        if (view == null || !view.isLaidOut() || view.getWidth() == 0 || view.getHeight() == 0) return null;
        if (!origin(view, view.getTranslationX(), view.getTranslationY())) return null;
        return new Bounds((int) Math.floor(localOrigin[0]), (int) Math.floor(localOrigin[1]),
                (int) Math.ceil(localOrigin[0] + view.getWidth()), (int) Math.ceil(localOrigin[1] + view.getHeight()));
    }

    // Every measured view is a descendant of the root; transformed layers never contain other transformed layers.
    private boolean origin(View view, float ownX, float ownY) {
        if (view == null) return false;
        float x = ownX;
        float y = ownY;
        View child = view;
        while (child != root) {
            ViewParent parent = child.getParent();
            if (!(parent instanceof View)) return false;
            View above = (View) parent;
            x += child.getLeft() - above.getScrollX();
            y += child.getTop() - above.getScrollY();
            if (above != root) {
                if (above.getScaleX() != 1 || above.getScaleY() != 1
                        || above.getRotation() != 0 || above.getRotationX() != 0 || above.getRotationY() != 0) return false;
                x += above.getTranslationX();
                y += above.getTranslationY();
            }
            child = above;
        }
        localOrigin[0] = x;
        localOrigin[1] = y;
        return true;
    }

    private Bounds safeBounds() {
        WindowInsets windowInsets = root.getRootWindowInsets();
        if (windowInsets == null) return null;
        Insets margins = insets(windowInsets);
        View decor = root.getRootView();
        root.getLocationOnScreen(rootScreen);
        decor.getLocationOnScreen(decorScreen);
        root.getWindowVisibleDisplayFrame(windowFrame);
        int left = Math.max(windowFrame.left, decorScreen[0] + margins.left) - rootScreen[0];
        int top = Math.max(windowFrame.top, decorScreen[1] + margins.top) - rootScreen[1];
        int right = Math.min(windowFrame.right, decorScreen[0] + decor.getWidth() - margins.right) - rootScreen[0];
        int bottom = Math.min(windowFrame.bottom, decorScreen[1] + decor.getHeight() - margins.bottom) - rootScreen[1];
        return new Bounds(Math.max(left, root.getPaddingLeft()), Math.max(top, root.getPaddingTop()),
                Math.min(right, root.getWidth() - root.getPaddingRight()),
                Math.min(bottom, root.getHeight() - root.getPaddingBottom()));
    }

    @SuppressWarnings("deprecation")
    private static Insets insets(WindowInsets value) {
        if (Build.VERSION.SDK_INT >= 30) return value.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars()
                | WindowInsets.Type.displayCutout() | WindowInsets.Type.mandatorySystemGestures());
        Insets gesture = value.getMandatorySystemGestureInsets();
        DisplayCutout cutout = value.getDisplayCutout();
        return Insets.of(Math.max(Math.max(value.getStableInsetLeft(), gesture.left), cutout == null ? 0 : cutout.getSafeInsetLeft()),
                Math.max(Math.max(value.getStableInsetTop(), gesture.top), cutout == null ? 0 : cutout.getSafeInsetTop()),
                Math.max(Math.max(value.getStableInsetRight(), gesture.right), cutout == null ? 0 : cutout.getSafeInsetRight()),
                Math.max(Math.max(value.getStableInsetBottom(), gesture.bottom), cutout == null ? 0 : cutout.getSafeInsetBottom()));
    }

    private static final class DisplayPort {
        private final Method coordinator;
        private final Field module;
        private final Method state;
        private final Method display;
        private final Field shade;
        private final Method longRecording;
        private Method captureBusy;
        private Object liveModule;
        private boolean wasRecording;

        DisplayPort(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> cameraBase = Class.forName("com.android.camera.a", false, loader);
            coordinator = cameraBase.getMethod("Kq");
            module = Class.forName("oh.b", false, loader).getField("o");
            state = Class.forName("com.android.camera.module.W", false, loader).getMethod("getModuleState");
            display = Class.forName("j6.f", false, loader).getMethod("t");
            shade = cameraBase.getField("y0");
            longRecording = Class.forName("com.android.camera.features.mode.capture.CaptureModule", false, loader)
                    .getMethod("isLongPressedRecording");
            try {
                captureBusy = Class.forName("com.android.camera.module.Camera2Module", false, loader)
                        .getMethod("isDoingAction");
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.w(TAG, "Capture busy signal unavailable for palette haptics", unavailable);
            }
        }

        Rect current(Activity camera) throws ReflectiveOperationException {
            Object owner = coordinator.invoke(camera);
            Object current = owner == null ? null : module.get(owner);
            liveModule = current;
            wasRecording = recording();
            if (current == null || wasRecording) return null;
            Object model = state.invoke(current);
            return model == null ? null : (Rect) display.invoke(model);
        }

        private boolean recording() throws ReflectiveOperationException {
            return longRecording.getDeclaringClass().isInstance(liveModule)
                    && Boolean.TRUE.equals(longRecording.invoke(liveModule));
        }

        boolean idleForHaptics() {
            if (captureBusy == null || !captureBusy.getDeclaringClass().isInstance(liveModule)) return false;
            try {
                return !recording() && Boolean.FALSE.equals(captureBusy.invoke(liveModule));
            } catch (ReflectiveOperationException unavailable) {
                Log.w(TAG, "Capture busy signal failed; suppressing palette haptics", unavailable);
                captureBusy = null;
                return false;
            }
        }

        boolean recordingChanged() {
            try {
                return recording() != wasRecording;
            } catch (ReflectiveOperationException failure) {
                return false;
            }
        }

        void clear() {
            liveModule = null;
            wasRecording = false;
        }

        View shade(Activity camera) {
            try {
                return (View) shade.get(camera);
            } catch (IllegalAccessException failure) {
                Log.w(TAG, "Preview shade inaccessible", failure);
                return null;
            }
        }
    }

    private static final class Pose {
        final View view;
        final float scaleX, scaleY, baseX, baseY;
        private final float anchorX, anchorY;
        private float appliedScaleX, appliedScaleY, appliedX, appliedY;

        Pose(View view, float anchorX, float anchorY) {
            this.view = view;
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            appliedScaleX = scaleX = view.getScaleX();
            appliedScaleY = scaleY = view.getScaleY();
            appliedX = baseX = view.getTranslationX();
            appliedY = baseY = view.getTranslationY();
        }

        void fit(PreviewFit fit) {
            apply(scaleX * fit.scale, scaleY * fit.scale,
                    baseX + fit.displayX(anchorX) - anchorX, baseY + fit.displayY(anchorY) - anchorY);
        }

        void move(int x, int y) { apply(scaleX, scaleY, baseX + x, baseY + y); }

        private void apply(float sx, float sy, float x, float y) {
            if (view.getScaleX() != sx) view.setScaleX(sx);
            if (view.getScaleY() != sy) view.setScaleY(sy);
            if (view.getTranslationX() != x) view.setTranslationX(x);
            if (view.getTranslationY() != y) view.setTranslationY(y);
            appliedScaleX = sx;
            appliedScaleY = sy;
            appliedX = x;
            appliedY = y;
        }

        void restore() {
            if (appliedScaleX != scaleX && view.getScaleX() == appliedScaleX) view.setScaleX(scaleX);
            if (appliedScaleY != scaleY && view.getScaleY() == appliedScaleY) view.setScaleY(scaleY);
            if (appliedX != baseX && view.getTranslationX() == appliedX) view.setTranslationX(baseX);
            if (appliedY != baseY && view.getTranslationY() == appliedY) view.setTranslationY(baseY);
            appliedScaleX = scaleX;
            appliedScaleY = scaleY;
            appliedX = baseX;
            appliedY = baseY;
        }
    }
}
