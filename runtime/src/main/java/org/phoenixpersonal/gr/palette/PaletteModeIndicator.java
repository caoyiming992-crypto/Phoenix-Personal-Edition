package org.phoenixpersonal.gr.palette;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.LayerDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.WeakHashMap;
import java.util.function.IntConsumer;

/** Decoration behind the existing native mode labels. Selection remains with the native mode view. */
public final class PaletteModeIndicator extends Drawable {
    private static final WeakHashMap<View, Material> MATERIALS = new WeakHashMap<>();
    private static final class Material {
        int mode = 2, depth = 100;
        WeakReference<PaletteModeIndicator> active;
    }
    public static void configure(Activity camera, int mode, int depth) {
        Material material = MATERIALS.computeIfAbsent(camera.getWindow().getDecorView(), v -> new Material());
        material.mode = mode;
        material.depth = depth;
        PaletteModeIndicator active = material.active == null ? null : material.active.get();
        if (active != null) {
            active.update();
            active.invalidateSelf();
        }
    }
    private final ViewGroup strip;
    private final int labelId;
    private final float density;
    private final Method nativeSelection;
    private Drawable original;
    private LayerDrawable installed;
    private final PaletteGlass rail;
    private final PaletteGlass indicator;
    private final Material material;
    private final float[] edges = new float[8];
    private final float[] previousEdges = new float[8];
    private final IntConsumer thermal = this::thermal;
    private final LocalGlassDeadline deadline = new LocalGlassDeadline(this::load);
    private final LocalGlassTrace glassTrace = new LocalGlassTrace("mode-rail");
    private final Paint chrome = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ModeRailOptics optics;
    private boolean watching, hot, slow, unavailable;
    private int alpha = 255;
    private ColorFilter filter;
    private final Rect viewport = new Rect();
    private final Rect nextRail = new Rect();
    private final Rect nextSelection = new Rect();
    private final Rect target = new Rect();
    private final Rect labelFrame = new Rect();
    private final RectF labelBounds = new RectF();
    private final RectF sampledRail = new RectF();
    private WeakReference<PaletteDock> previewGlass;
    private final Matrix stripToGlobal = new Matrix();
    private final Matrix globalToStrip = new Matrix();
    private final Matrix labelToGlobal = new Matrix();
    private final PaletteSpring left = new PaletteSpring(0, .35);
    private final PaletteSpring top = new PaletteSpring(0, .35);
    private final PaletteSpring right = new PaletteSpring(0, .35);
    private final PaletteSpring bottom = new PaletteSpring(0, .35);
    private final Runnable frame = this::step;
    private boolean pending, dragging;
    private boolean detached;
    private long previousNanos;

    public static PaletteModeIndicator attach(View modeSelect, int labelId) {
        return modeSelect instanceof ViewGroup ? new PaletteModeIndicator((ViewGroup) modeSelect, labelId) : null;
    }

    void previewGlass(PaletteDock dock) {
        if (previewGlass == null || previewGlass.get() != dock) previewGlass = new WeakReference<>(dock);
    }

    private PaletteModeIndicator(ViewGroup strip, int labelId) {
        this.strip = strip;
        this.labelId = labelId;
        material = MATERIALS.computeIfAbsent(strip.getRootView(), v -> new Material());
        material.active = new WeakReference<>(this);
        density = strip.getResources().getDisplayMetrics().density;
        nativeSelection = selectionMethod(strip);
        rail = new PaletteGlass(strip.getContext());
        rail.setEnabled(true);
        rail.setAlpha(108);
        indicator = PaletteGlass.tabLens(strip.getContext());
        indicator.setEnabled(true);
        indicator.setEmphasis(.7f);
        ownBackground();
    }

    private void ownBackground() {
        original = strip.getBackground();
        // Do not stack a translucent finish on top of the old opaque rectangle. Keep its
        // state, intrinsic padding and fallback when the native labels cannot be measured.
        DrawableWrapper fallback = original == null ? null : new DrawableWrapper(original) {
            @Override public void draw(Canvas canvas) {
                if (rail.getBounds().isEmpty()) super.draw(canvas);
            }
        };
        installed = new LayerDrawable(fallback == null ? new Drawable[]{this} : new Drawable[]{fallback, this});
        installed.setPaddingMode(LayerDrawable.PADDING_MODE_STACK);
        installBackground(installed);
        if (original != null) original.setCallback(fallback);
    }

    /** Called after the frozen RecyclerView has moved/recycled its children or finished snapping. */
    public static void nativeScroll(View strip, int state) {
        Material material = MATERIALS.get(strip.getRootView());
        PaletteModeIndicator owner = material == null || material.active == null ? null : material.active.get();
        if (owner == null || owner.strip != strip || owner.detached) return;
        if (state >= 0) owner.dragging = state == 1;
        owner.update();
    }

    private static Method selectionMethod(View strip) {
        try {
            return strip.getClass().getMethod("getCurSelectMode");
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private Object nativeSelectedMode() {
        if (nativeSelection == null) return null;
        try {
            return nativeSelection.invoke(strip);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    public void update() {
        if (detached || !strip.isShown()
                || !PaletteGlass.standardEnabled(strip.getContext()) || !strip.getLocalVisibleRect(viewport)) {
            clear();
            return;
        }
        if (strip.getBackground() != installed) {
            trace("background-replaced", false);
            ownBackground();
        }
        measure();
        if (nextRail.isEmpty()) trace("no-labels", false);
        refreshMaterial();
        if (!nextRail.equals(rail.getBounds())) {
            rail.setBounds(nextRail);
            invalidateSelf();
        }
        if (nextSelection.isEmpty()) {
            clearSelection();
            return;
        }
        boolean jump = dragging || target.isEmpty() || !ValueAnimator.areAnimatorsEnabled()
                || !NativeControlMotion.modeAnimationEnabled(strip);
        if (target.equals(nextSelection) && !jump) return;
        target.set(nextSelection);
        if (jump) {
            stop();
            left.jump(target.left);
            top.jump(target.top);
            right.jump(target.right);
            bottom.jump(target.bottom);
            paintPosition();
            return;
        }
        left.retarget(target.left);
        top.retarget(target.top);
        right.retarget(target.right);
        bottom.retarget(target.bottom);
        if (!pending) {
            previousNanos = System.nanoTime();
            postFrame();
        }
    }

    private void measure() {
        System.arraycopy(edges,0,previousEdges,0,edges.length);
        Arrays.fill(edges,-100000f);
        int count = 0;
        nextRail.setEmpty();
        nextSelection.setEmpty();
        stripToGlobal.reset();
        strip.transformMatrixToGlobal(stripToGlobal);
        if (!stripToGlobal.invert(globalToStrip)) return;
        Object selectedMode = nativeSelectedMode();
        for (int i = 0; i < strip.getChildCount(); i++) {
            View item = strip.getChildAt(i);
            View label = item.findViewById(labelId);
            if (label == null || !label.isShown() || label.getWidth() == 0 || label.getHeight() == 0) continue;
            labelBounds.set(0, 0, label.getWidth(), label.getHeight());
            labelToGlobal.reset();
            label.transformMatrixToGlobal(labelToGlobal);
            labelToGlobal.postConcat(globalToStrip);
            labelToGlobal.mapRect(labelBounds);
            boolean matchesMode = selectedMode != null && selectedMode.equals(item.getTag());
            if (!labelBounds.intersect(viewport.left, viewport.top, viewport.right, viewport.bottom)) continue;
            labelBounds.inset(-10 * density, -5 * density);
            labelBounds.roundOut(labelFrame);
            if (!labelFrame.intersect(viewport)) continue;
            if (count < edges.length) edges[count++] = labelFrame.exactCenterX();
            nextRail.union(labelFrame);
            if (matchesMode || (selectedMode == null && label.isSelected() && nextSelection.isEmpty())) {
                nextSelection.set(labelFrame);
            }
        }
        if (!nextRail.isEmpty()) {
            nextRail.inset(-Math.round(5 * density), -Math.round(3 * density));
            nextRail.intersect(viewport);
        }
        if (!Arrays.equals(previousEdges,edges)) invalidateSelf();
    }

    private void step() {
        if (!pending) return;
        pending = false;
        if (!strip.isAttachedToWindow() || !strip.isShown() || strip.getWindowVisibility() != View.VISIBLE) {
            clear();
            return;
        }
        if (!ValueAnimator.areAnimatorsEnabled() || !NativeControlMotion.modeAnimationEnabled(strip)) {
            update();
            return;
        }
        long now = System.nanoTime();
        double elapsed = PaletteSpring.elapsedSeconds(now, previousNanos);
        previousNanos = now;
        left.advance(elapsed);
        top.advance(elapsed);
        right.advance(elapsed);
        bottom.advance(elapsed);
        paintPosition();
        if (!left.settled() || !top.settled() || !right.settled() || !bottom.settled()) postFrame();
    }

    private void paintPosition() {
        double horizontal = Math.min(2.5 * density, Math.abs(left.velocity() + right.velocity()) / 600);
        double vertical = Math.min(2.5 * density, Math.abs(top.velocity() + bottom.velocity()) / 600);
        int l = (int) Math.round(left.value() - horizontal);
        int t = (int) Math.round(top.value() - vertical);
        int r = (int) Math.round(right.value() + horizontal);
        int b = (int) Math.round(bottom.value() + vertical);
        Rect old = indicator.getBounds();
        if (old.left != l || old.top != t || old.right != r || old.bottom != b) {
            indicator.setBounds(l, t, r, b);
            invalidateSelf();
        }
    }

    private void postFrame() {
        pending = true;
        strip.postOnAnimation(frame);
    }

    private void stop() {
        if (pending) strip.removeCallbacks(frame);
        pending = false;
    }

    private void clearSelection() {
        stop();
        target.setEmpty();
        if (indicator.getBounds().isEmpty()) return;
        indicator.setBounds(0, 0, 0, 0);
        invalidateSelf();
    }

    private void clear() {
        dropOptics();
        clearSelection();
        if (rail.getBounds().isEmpty()) return;
        rail.setBounds(0, 0, 0, 0);
        invalidateSelf();
    }

    public void detach() {
        detached = true;
        trace("detached", false);
        if (material.active != null && material.active.get() == this) material.active = null;
        clear();
        if (strip.getBackground() == installed) installBackground(original);
    }

    private void installBackground(Drawable background) {
        int start = strip.getPaddingStart();
        int top = strip.getPaddingTop();
        int end = strip.getPaddingEnd();
        int bottom = strip.getPaddingBottom();
        strip.setBackground(background);
        if (strip.getPaddingStart() != start || strip.getPaddingTop() != top
                || strip.getPaddingEnd() != end || strip.getPaddingBottom() != bottom) {
            strip.setPaddingRelative(start, top, end, bottom);
        }
    }

    @Override public void draw(Canvas canvas) {
        if (rail.getBounds().isEmpty()) return;
        int saved = canvas.save();
        canvas.clipRect(viewport);
        Rect r = rail.getBounds(), s = indicator.getBounds();
        boolean hardware = canvas.isHardwareAccelerated();
        PaletteDock dock = previewGlass == null ? null : previewGlass.get();
        sampledRail.set(r);
        if (dock != null && material.mode == 2 && !hot && !slow && filter == null && hardware
                && dock.drawModeGlass(canvas, strip, sampledRail, density, material.depth, alpha)) {
            capsule(canvas, r, .55f, 0x70d1e1dc, .8f);
            if (!s.isEmpty()) capsule(canvas, s, .6f, 0x303d6556, 0);
            trace("live-surface-drawn", hardware);
        } else if (optics != null && filter == null && hardware) {
            optics.draw(canvas,r,s,edges,material.depth,alpha);
            trace(s.isEmpty() ? "no-selection" : "local-labels-drawn", hardware);
        } else {
            // A bounded dark veil gives white OEM labels contrast over a sunlit preview.
            capsule(canvas, r, 0, material.mode == 0 ? 0xff19251e : 0xd919251e, 0);
            capsule(canvas, r, .55f, 0x64bad3c4, .8f);
            if (!s.isEmpty()) capsule(canvas, s, .6f, 0xf1456050, 0);
            trace(s.isEmpty() ? "no-selection" : material.mode == 0 ? "solid"
                    : material.mode == 1 ? "light" : hot ? "thermal" : slow ? "deadline"
                    : Build.VERSION.SDK_INT < 33 ? "unsupported-api"
                    : unavailable ? "shader-unavailable" : filter != null ? "color-filter"
                    : !strip.isHardwareAccelerated() ? "view-software"
                    : "canvas-software", hardware);
        }
        if (!s.isEmpty()) {
            capsule(canvas, s, .8f, 0xc8d5e1e7, 1.25f);
            // A short register under the selected word remains legible on bright and dark scenes.
            float half = Math.min(6 * density, s.width() * .14f);
            float y = s.bottom - 3 * density;
            ink(PaletteAppearance.ACCENT, 0);
            canvas.drawRoundRect(s.exactCenterX()-half, y-density, s.exactCenterX()+half, y+density,
                    density, density, chrome);
        }
        canvas.restoreToCount(saved);
    }

    private void capsule(Canvas canvas, Rect r, float inset, int color, float stroke) {
        float pad = inset * density, radius = Math.max(0, r.height() * .5f-pad);
        ink(color, stroke);
        canvas.drawRoundRect(r.left+pad, r.top+pad, r.right-pad, r.bottom-pad, radius, radius, chrome);
    }

    private void ink(int color, float stroke) {
        chrome.setColor(color);
        chrome.setAlpha(Math.round((color >>> 24) * (alpha / 255f)));
        chrome.setColorFilter(filter);
        chrome.setStyle(stroke > 0 ? Paint.Style.STROKE : Paint.Style.FILL);
        chrome.setStrokeWidth(stroke * density);
    }

    private void trace(String state, boolean hardware) {
        glassTrace.record(strip, state, material.mode, material.depth, watching, slow, hardware);
    }

    @Override public void setAlpha(int alpha) {
        this.alpha = alpha;
        rail.setAlpha(material.mode == 0 ? alpha : Math.round(alpha * (108f / 255f)));
        indicator.setAlpha(alpha);
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
        this.filter = filter;
        rail.setColorFilter(filter);
        indicator.setColorFilter(filter);
        invalidateSelf();
    }

    private void refreshMaterial() {
        boolean flat = material.mode == 0;
        rail.setEnabled(!flat);
        rail.setAlpha(flat ? alpha : Math.round(alpha * (108f / 255f)));
        indicator.setEnabled(!flat);
        if (material.mode != 2 || nextRail.isEmpty() || Build.VERSION.SDK_INT < 33 || !strip.isHardwareAccelerated()) {
            dropOptics();
            return;
        }
        if (!watching) {
            watching = true;
            hot = LocalGlassThermal.watch(strip,thermal) >= PowerManager.THERMAL_STATUS_MODERATE;
            deadline.start(strip);
        }
        if (!hot && !slow && optics == null && !unavailable) {
            try { optics = new ModeRailOptics(strip.getContext()); }
            catch (java.io.IOException | RuntimeException | LinkageError e) {
                unavailable = true;
                Log.w("PhoenixPaletteOptics","Native label rail optics unavailable", e);
            }
        }
    }

    private void thermal(int status) {
        boolean next = status >= PowerManager.THERMAL_STATUS_MODERATE;
        if (!watching || hot == next) return;
        hot = next;
        if (hot) optics = null;
        else refreshMaterial();
        invalidateSelf();
    }

    private void load(boolean limited) {
        if (!watching || slow == limited) return;
        slow = limited;
        if (slow) optics = null;
        else refreshMaterial();
        invalidateSelf();
    }

    private void dropOptics() {
        if (watching) LocalGlassThermal.unwatch(thermal);
        deadline.stop();
        watching = hot = slow = false;
        optics = null;
    }

    @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
