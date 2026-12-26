package org.phoenixpersonal.gr.palette;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import org.phoenixpersonal.gr.color.ColorParams;
import org.phoenixpersonal.gr.palette.PaletteAppearance.Mark;
import org.phoenixpersonal.gr.palette.PaletteLayout.Bounds;
import org.phoenixpersonal.gr.palette.PaletteLayout.CameraPlacement;
import org.phoenixpersonal.gr.palette.PaletteLayout.Frame;
import org.phoenixpersonal.gr.palette.PaletteLayout.GeometryCache;

/** Style controls over the original camera composition. Empty space passes input to the OEM view. */
public final class PaletteDock extends FrameLayout implements PaletteGesture.Sink {
    private static final WeakHashMap<Activity, WeakReference<PaletteDock>> DOCKS = new WeakHashMap<>();

    public interface Host {
        ColorParams params();
        int strength();
        boolean captureReady();
        boolean publish(ColorParams params, int strength);
        default boolean previewSupported() { return captureReady(); }
        default boolean motionCopyEnabled() { return false; }
        default boolean motionDirect() { return false; }
        default boolean temporarySession() { return false; }
        default boolean motionPreview() { return false; }
        default boolean comparisonSupported() { return false; }
        default boolean showOriginalComparison(boolean held) { return false; }
        default boolean simplifiedVideo() { return false; }
        default boolean preparing() { return false; }
        default boolean previewUnavailable() { return false; }
        default String baseStyleName() { return "原图"; }
        default String styleId() { return null; }
        default boolean chooseStyle(String id) { return false; }
        default boolean resetStyle() { return false; }
        default int texture() { return -1; }
        default View nativeSoftControl() { return null; }
        default boolean chooseTexture(int mode) { return false; }
        default boolean activeLook() { return !params().isNeutral() && strength() > 0; }
        default boolean hasRecipes() { return false; }
        default View recipes(Context context, Runnable refresh) { return null; }
    }

    private enum Page { CLOSED, PAD, OPTIONS, TEXTURE, PROFESSIONAL, QUIET }

    interface Geometry {
        CameraPlacement placement();
        void observe(Runnable invalidate);
        boolean stateChanged(boolean fitted);
        default boolean canMoveShutter(int dx, int dy) { return true; }
        default boolean canGiveHapticFeedback() { return false; }
        void apply(Frame frame);
        default PaletteLayout.PreviewFit displayedPreview(Frame frame) { return frame.fit; }
        default PaletteLayout.PreviewFit glassPreview(Frame frame) { return displayedPreview(frame); }
        default boolean glassSupported() { return false; }
        default PreviewSurfaceGlass.Source glassSource() { return null; }
        default void invalidateGlassChrome() {}
        void closed();
        void clear();
    }

    private final Activity activity;
    private final Host host;
    private final Geometry geometry;
    private final FrameLayout nativeParent;
    private final ViewTreeObserver.OnGlobalLayoutListener layoutListener = this::markGeometryDirty;
    private final ViewTreeObserver.OnScrollChangedListener scrollListener = this::markGeometryDirty;
    private final ViewTreeObserver.OnPreDrawListener drawListener = () -> {
        refreshLayout();
        return true;
    };
    private final GeometryCache geometryCache;
    private final PaletteHaptics haptics;
    private final Frame frame = new Frame();
    private final RectF previewBounds = new RectF();
    private final RectF controlGlass = new RectF();
    private final int[] drawOrigin = new int[2], rootOrigin = new int[2];
    private final PreviewSurfaceGlass previewGlass;
    private final PaletteGlass previewRim;
    private final FrameLayout content;
    private final View trigger;
    private View settings, panelSettings;
    private Runnable settingsAction;
    private boolean partitioned;
    private int trackMaterial = -1, trackDepth = 100;
    private int surfaceMaterial = 2;
    private int synchronizedValues;
    private View stylePlate;
    private PaletteGlass readoutRim;
    private static final long QUIET_DELAY_MS = 10_000;
    private boolean automaticQuiet;
    private final Runnable enterQuiet = this::enterQuietWhenIdle;
    private boolean moveShutter;
    private boolean shutterInNativeRow;
    private boolean padHaptics = true;
    private int shutterPosition, refreshPreference;
    private View back, more, header;
    private FrameLayout scene;
    private final Runnable artworkReady = this::refreshArtwork;
    private ViewTreeObserver observed;
    private PaletteMotion motion;
    private PaletteRefresh frameRate;
    private CameraPlacement placement;
    private WindowInsets windowInsets;
    private View page;
    private int optionHeight, optionColumns;
    private String previewStatus = "";
    private boolean tentativeStyle;
    private Runnable qualityAction;
    private Runnable diagnosticsAction;
    private float progress;
    private boolean motionSettled;
    private float sampledPadX = Float.NaN;
    private float sampledPadY = Float.NaN;
    private boolean route;
    private boolean panelStream;
    private Page state = Page.CLOSED;
    private PalettePresets presets;
    private PalettePad pad;
    private PaletteStyleControls.Strength strength;
    private PaletteStyleControls.Readout numbers;
    private View[] textureCards;
    private ImageView[] textureImages;
    private LinearLayout textureChoices;
    private TextView textureNote;
    private View reset;
    private TextView title, neighborTitle;
    private TextView status;
    private PaletteAdvanced advancedView;

    private PaletteDock(Activity activity, FrameLayout parent, Host host, Geometry geometry) {
        super(parent.getContext());
        this.activity = activity;
        this.host = host;
        this.geometry = geometry;
        nativeParent = parent;
        geometryCache = new GeometryCache(() -> route && isAttachedToWindow() ? geometry.placement() : null);
        haptics = new PaletteHaptics(() -> padHaptics && geometry.canGiveHapticFeedback());
        previewRim = PaletteGlass.cameraSurface(getContext());
        previewGlass = new PreviewSurfaceGlass(this, geometry::glassSource, () -> {
            postInvalidateOnAnimation();
            geometry.invalidateGlassChrome();
        });
        setWillNotDraw(false);
        setVisibility(INVISIBLE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        content = new FrameLayout(getContext());
        addView(content, atOrigin(0, 0));
        trigger = icon(Mark.PALETTE, "打开摄影风格", () -> navigate(open() ? Page.CLOSED : Page.PAD));
        addView(trigger, atOrigin(0, 0));
    }

    static PaletteDock bind(Activity activity, FrameLayout parent, Host host, Geometry geometry) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child instanceof PaletteDock) {
                ((PaletteDock) child).unbind();
                break;
            }
        }
        PaletteDock dock = new PaletteDock(activity, parent, host, geometry);
        DOCKS.put(activity, new WeakReference<>(dock));
        parent.addView(dock, atOrigin(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        return dock;
    }

    static PaletteDock find(Activity activity) {
        WeakReference<PaletteDock> reference = DOCKS.get(activity);
        return reference == null ? null : reference.get();
    }

    boolean boundTo(Host expected, View root) { return host == expected && nativeParent == root; }
    Geometry geometry() { return geometry; }
    View textureControl() { return host.nativeSoftControl(); }

    public void unbind() {
        if (getParent() == nativeParent) nativeParent.removeView(this);
        else {
            geometry.clear();
            if (find(activity) == this) DOCKS.remove(activity);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        DOCKS.put(activity, new WeakReference<>(this));
        motion = new PaletteMotion(this, 0, 2, this::onMotion);
        frameRate = new PaletteRefresh(content);
        frameRate.setPreference(refreshPreference);
        geometry.observe(this::invalidateGeometry);
        observed = nativeParent.getViewTreeObserver();
        observed.addOnGlobalLayoutListener(layoutListener);
        observed.addOnScrollChangedListener(scrollListener);
        observed.addOnPreDrawListener(drawListener);
        PaletteStyleArt.prepare(getContext(), artworkReady);
        invalidateGeometry();
        refresh();
    }

    @Override protected void onDetachedFromWindow() {
        if (observed != null && observed.isAlive()) {
            observed.removeOnGlobalLayoutListener(layoutListener);
            observed.removeOnScrollChangedListener(scrollListener);
            observed.removeOnPreDrawListener(drawListener);
        }
        observed = null;
        geometry.observe(null);
        if (find(activity) == this) DOCKS.remove(activity);
        hide();
        if (motion != null) motion.dispose();
        motion = null;
        frameRate = null;
        windowInsets = null;
        super.onDetachedFromWindow();
    }

    @Override protected void onWindowVisibilityChanged(int state) {
        super.onWindowVisibilityChanged(state);
        if (geometryCache == null) return;
        if (state != VISIBLE) hide(); else invalidateGeometry();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (geometryCache == null) return;
        if (!focused) hide(); else invalidateGeometry();
    }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        if (!insets.equals(windowInsets)) {
            windowInsets = insets;
            invalidateGeometry();
        }
        return super.onApplyWindowInsets(insets);
    }

    private void markGeometryDirty() { geometryCache.invalidate(); }

    void invalidateGeometry() {
        markGeometryDirty();
        nativeParent.postInvalidateOnAnimation();
    }

    /** The host publishes route and style changes on the view thread. */
    public void refresh() {
        refreshLayout();
        syncValues();
    }

    private void refreshLayout() {
        boolean supported = host.previewSupported() && hasWindowFocus() && getWindowVisibility() == VISIBLE;
        if (supported != route) {
            route = supported;
            geometryCache.invalidate();
        }
        if (supported && geometry.stateChanged(progress > 0)) geometryCache.invalidate();
        CameraPlacement next = geometryCache.current();
        if (next == placement) return;
        if (next == null) {
            hide();
            return;
        }
        boolean first = placement == null;
        boolean rotatedMenu = !first && next.side != placement.side && state == Page.OPTIONS;
        placement = next;
        resolveShutterPlacement();
        position(trigger, next.trigger);
        if (settings != null && next.settings != null) position(settings, next.settings);
        position(content, next.panelContainer);
        if (rotatedMenu) buildPage(); else positionPage();
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        if (first) syncValues();
        applyMotion();
    }

    private void hide() {
        previewGlass.setEnabled(false);
        removeCallbacks(enterQuiet);
        placement = null;
        geometryCache.invalidate();
        state = Page.CLOSED;
        progress = 0;
        if (motion != null) motion.jumpTo(false);
        if (frameRate != null) frameRate.clear();
        panelStream = false;
        content.setAlpha(0);
        content.setVisibility(INVISIBLE);
        geometry.clear();
        clearContent();
        if (trigger != null) trigger.setContentDescription("打开摄影风格");
        setVisibility(INVISIBLE);
    }

    private void position(View child, Bounds bounds) {
        position(child, bounds, getLeft(), getTop());
    }

    private void positionPage() {
        if (page == null || placement == null) return;
        Bounds bounds = scene == null ? placement.advanced : placement.quick;
        if (state == Page.OPTIONS || state == Page.TEXTURE) {
            Bounds safe = placement.quick;
            int margin = dp(8);
            int width = Math.min(dp(placement.side && state == Page.OPTIONS ? 324 : 268), safe.width() - 2 * margin);
            int right = placement.side ? safe.left + width + margin : safe.right - margin;
            int top = safe.top + Math.max(dp(56), Math.round(safe.height() * .1f));
            int maxBottom = placement.side ? safe.bottom - margin
                    : Math.min(safe.bottom - margin, placement.advanced.bottom);
            int height = Math.min(maxBottom - top, dp(state == Page.TEXTURE ? 158 : optionHeight));
            bounds = new Bounds(right - width, top, right, top + Math.max(dp(48), height));
        }
        position(page, bounds, placement.panelContainer.left, placement.panelContainer.top);
        if (scene != null) positionScene(bounds);
    }

    private static void position(View child, Bounds bounds, int originX, int originY) {
        int left = bounds.left - originX;
        int top = bounds.top - originY;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) child.getLayoutParams();
        if (lp.leftMargin != left || lp.topMargin != top || lp.width != bounds.width() || lp.height != bounds.height()) {
            lp.leftMargin = left;
            lp.topMargin = top;
            lp.width = bounds.width();
            lp.height = bounds.height();
            child.setLayoutParams(lp);
        }
    }

    private static FrameLayout.LayoutParams atOrigin(int width, int height) {
        return new FrameLayout.LayoutParams(width, height, Gravity.TOP | Gravity.LEFT);
    }

    private void onMotion(float amount, boolean settled) {
        progress = amount;
        motionSettled = settled;
        if (frameRate != null) frameRate.animation(!settled);
        applyMotion();
        if (settled && amount == 0) clearContent();
    }

    private void applyMotion() {
        if (placement == null) return;
        placement.frameAt(progress, partitioned, shutterPosition, frame);
        if (!moveShutter) frame.shutterX = frame.shutterY = 0;
        else if (shutterInNativeRow) {
            if (placement.side) frame.shutterX = 0;
            else frame.shutterY = 0;
        }
        float reveal = frame.visibility;
        if (reveal > 0) geometry.apply(frame);
        content.setVisibility(reveal > 0 ? VISIBLE : INVISIBLE);
        content.setAlpha(reveal);
        content.setTranslationY((1 - reveal) * dp(10));
        if (reveal == 0) geometry.closed();
        fadeShortcut(trigger, reveal);
        if (settings != null) fadeShortcut(settings, placement.settings == null ? 1 : reveal);
        updatePreviewGlass();
        invalidate();
    }

    private void fadeShortcut(View shortcut, float reveal) {
        shortcut.setAlpha(1 - reveal);
        shortcut.setVisibility(reveal >= 1 ? INVISIBLE : VISIBLE);
        shortcut.setEnabled(!open() && reveal == 0);
        shortcut.setImportantForAccessibility(open() ? IMPORTANT_FOR_ACCESSIBILITY_NO : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (placement == null || surfaceMaterial == 0) return;
        PaletteLayout.PreviewFit fit = geometry.glassPreview(frame);
        if (fit == null) return;
        previewBounds.set(fit.left - getLeft(), fit.top - getTop(),
                fit.displayX(fit.source.right) - getLeft(), fit.displayY(fit.source.bottom) - getTop());
        float density = getResources().getDisplayMetrics().density;
        if (!previewGlass.draw(canvas, previewBounds, previewBounds, 24 * density, density,
                trackDepth / 100f, .8f + .2f * frame.visibility, true) && frame.visibility > 0) {
            previewRim.drawRim(canvas, previewBounds, Math.round(frame.visibility * rimOpacity()));
        }
        if (strength != null && strength.isShown()) {
            strength.getLocationInWindow(drawOrigin);
            getLocationInWindow(rootOrigin);
            float x = drawOrigin[0] - rootOrigin[0], y = drawOrigin[1] - rootOrigin[1] + 3 * density;
            float height = Math.min(strength.getHeight() - 3 * density, 30 * density);
            controlGlass.set(x, y, x + strength.getWidth(), y + height);
            previewGlass.draw(canvas, previewBounds, controlGlass, height * .5f, density,
                    trackDepth / 100f, frame.visibility, false);
        }
    }

    void forgetPreviewGlass() { previewGlass.forget(); }

    private void updatePreviewGlass() {
        previewGlass.setEnabled(isShown() && hasWindowFocus() && placement != null && surfaceMaterial == 2
                && trackDepth > 0 && geometry.glassSupported());
    }

    boolean drawModeGlass(Canvas canvas, View strip, RectF region, float density, int depth, int alpha) {
        if (placement == null || depth <= 0) return false;
        PaletteLayout.PreviewFit fit = geometry.glassPreview(frame);
        if (fit == null) return false;
        strip.getLocationInWindow(drawOrigin);
        nativeParent.getLocationInWindow(rootOrigin);
        float dx = rootOrigin[0] - drawOrigin[0], dy = rootOrigin[1] - drawOrigin[1];
        previewBounds.set(fit.left + dx, fit.top + dy,
                fit.displayX(fit.source.right) + dx, fit.displayY(fit.source.bottom) + dy);
        return previewGlass.draw(canvas, previewBounds, region, region.height() * .5f, density,
                depth / 100f, alpha / 255f, false);
    }

    public void setStyleLayout(boolean partitioned, int shutterPosition) {
        if (this.partitioned == partitioned && this.shutterPosition == shutterPosition) return;
        this.partitioned = partitioned;
        this.shutterPosition = shutterPosition;
        resolveShutterPlacement();
        positionPage();
        applyMotion();
    }

    private void resolveShutterPlacement() {
        if (placement == null) return;
        placement.frameAt(1, partitioned, shutterPosition, frame);
        shutterInNativeRow = false;
        moveShutter = !host.simplifiedVideo() && geometry.canMoveShutter(frame.shutterX, frame.shutterY);
        if (!moveShutter && !host.simplifiedVideo()) {
            // A full-width bottom bar may accept the requested side but reject the diagonal move
            // up into the preview. Keep the OEM cross-axis coordinate and its dispatch chain.
            shutterInNativeRow = geometry.canMoveShutter(placement.side ? 0 : frame.shutterX,
                    placement.side ? frame.shutterY : 0);
            moveShutter = shutterInNativeRow;
        }
    }

    public void setInteractionOptions(int refreshRate, boolean padHaptics) {
        refreshPreference = refreshRate;
        this.padHaptics = padHaptics;
        if (frameRate != null) frameRate.setPreference(refreshRate);
    }

    void followPreviewSwipe(float fraction) {
        if (previewSwipeEnabled()) presets.followPreview(fraction);
    }

    void finishPreviewSwipe(int direction) {
        if (presets != null) presets.finishPreview(previewSwipeEnabled() ? direction : 0);
    }

    public boolean previewSwipe(int direction) {
        return previewSwipeEnabled() && presets != null && presets.step(direction);
    }

    public boolean previewSwipeEnabled() { return state == Page.PAD && motionSettled && progress == 1 && placement != null; }

    public boolean acceptsPreviewSwipe(float rootX, float rootY) {
        if (!previewSwipeEnabled() || !frame.fit.contains(rootX, rootY)) return false;
        if (inside(placement.shutter, rootX - frame.shutterX, rootY - frame.shutterY)) return false;
        float x = rootX - placement.quick.left;
        float y = rootY - placement.quick.top;
        for (int i = 0; i < scene.getChildCount(); i++) {
            View control = scene.getChildAt(i);
            if (control.getVisibility() == VISIBLE && x >= control.getLeft() && x < control.getRight()
                    && y >= control.getTop() && y < control.getBottom()) return false;
        }
        return true;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            removeCallbacks(enterQuiet);
            panelStream = false;
            float x = event.getX() + getLeft();
            float y = event.getY() + getTop();
            if (placement != null && (inside(placement.shutter, x - frame.shutterX, y - frame.shutterY)
                    || progress > 0 && !motionSettled)) return false;
            if (placement == null || (!inside(placement.trigger, x, y)
                    && !(settings != null && settings.isEnabled() && inside(placement.settings, x, y))
                    && (!open() || !frame.contains(x, y)))) return false;
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_DOWN) panelStream = handled;
        if (panelStream && frameRate != null) frameRate.touch(action);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (panelStream) armQuiet();
            panelStream = false;
        }
        return handled;
    }

    public void notePreviewTouch(int action) {
        if (!automaticQuiet || state != Page.PAD) return;
        if (action == MotionEvent.ACTION_DOWN) removeCallbacks(enterQuiet);
        else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) armQuiet();
    }

    private void armQuiet() {
        removeCallbacks(enterQuiet);
        if (automaticQuiet && state == Page.PAD && !isAccessibilityFocused()) {
            android.view.accessibility.AccessibilityManager accessibility =
                    getContext().getSystemService(android.view.accessibility.AccessibilityManager.class);
            if (accessibility == null || !accessibility.isTouchExplorationEnabled()) postDelayed(enterQuiet, QUIET_DELAY_MS);
        }
    }

    private void enterQuietWhenIdle() {
        // The native geometry adapter checks Camera2Module.isDoingAction and long-press recording here.
        if (state == Page.PAD && !panelStream && geometry.canGiveHapticFeedback()
                && hasWindowFocus() && !host.preparing() && !host.previewUnavailable()) navigate(Page.QUIET);
    }

    private static boolean inside(Bounds bounds, float x, float y) {
        return bounds != null && x >= bounds.left && x < bounds.right && y >= bounds.top && y < bounds.bottom;
    }

    boolean closeFromBack() {
        switch (state) {
            case CLOSED: return progress != 0;
            case PAD: navigate(Page.CLOSED); break;
            case PROFESSIONAL:
            case TEXTURE: navigate(Page.OPTIONS); break;
            default: navigate(Page.PAD); break;
        }
        return true;
    }

    private boolean open() { return state != Page.CLOSED; }

    private void navigate(Page next) {
        if (next == state || (next != Page.CLOSED && (placement == null || !host.previewSupported()))) return;
        removeCallbacks(enterQuiet);
        if (presets != null) presets.cancelComparison();
        Page previous = state;
        state = next;
        trigger.setContentDescription(open() ? "关闭摄影风格" : "打开摄影风格");
        content.setImportantForAccessibility(open() ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (open()) {
            buildPage();
            if (previous == Page.CLOSED) invalidateGeometry();
        }
        syncValues();
        motion.setTarget(!open() ? 0 : state == Page.PROFESSIONAL ? 2 : 1);
        armQuiet();
    }

    private void buildPage() {
        clearContent();
        if (state == Page.PAD || state == Page.QUIET) buildScene();
        else if (state == Page.PROFESSIONAL) buildProfessional();
        else buildOptions();
        if (scene == null) {
            page.setClickable(true);
            if (state == Page.PROFESSIONAL) page.setBackground(new PaletteGlass(getContext()));
            else page.setBackground(PhoenixUi.surface(getContext(), PaletteAppearance.PANEL, PaletteAppearance.LINE, 24));
        }
        content.addView(page, atOrigin(0, 0));
        positionPage();
    }

    private void clearContent() {
        if (content != null) content.removeAllViews();
        page = null;
        presets = null;
        pad = null;
        sampledPadX = sampledPadY = Float.NaN;
        strength = null;
        numbers = null;
        scene = null;
        header = back = more = panelSettings = null;
        textureCards = null;
        textureImages = null;
        textureChoices = null;
        textureNote = null;
        reset = null;
        title = neighborTitle = null;
        stylePlate = null;
        readoutRim = null;
        tentativeStyle = false;
        status = null;
        advancedView = null;
    }

    private void buildScene() {
        Context context = getContext();
        scene = new FrameLayout(context);
        page = scene;
        if (state == Page.QUIET) {
            back = icon(Mark.PALETTE, "显示风格控制", () -> navigate(Page.PAD));
            status = PaletteAppearance.label(context, 11);
            status.setTextColor(PaletteAppearance.PAPER);
            status.setShadowLayer(dp(2), 0, 0, 0xff000000);
            scene.addView(back, atOrigin(0, 0));
            scene.addView(status, atOrigin(0, 0));
            return;
        }
        FrameLayout capsule = new FrameLayout(context);
        View rim = new View(context);
        PaletteGlass readoutSurface = PaletteGlass.cameraSurface(context);
        readoutSurface.setEnabled(surfaceMaterial != 0);
        rim.setBackground(readoutRim = readoutSurface);
        capsule.addView(rim, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(getResources().getConfiguration().fontScale > 1.2f ? 44 : 32), Gravity.CENTER));
        header = capsule;
        numbers = new PaletteStyleControls.Readout(context);
        FrameLayout.LayoutParams readout = atOrigin(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        readout.rightMargin = dp(48);
        capsule.addView(numbers, readout);
        reset = icon(Mark.RESET, "还原当前风格", this::resetCurrentPage);
        anchor(capsule, reset, 48, 48, Gravity.RIGHT | Gravity.CENTER_VERTICAL, 0, 0);
        back = icon(Mark.BACK, "关闭摄影风格", () -> navigate(Page.CLOSED));
        more = icon(Mark.PALETTE, "风格选项", () -> navigate(Page.OPTIONS));
        stylePlate = new View(context);
        stylePlate.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        PaletteGlass plate = PaletteGlass.cameraSurface(context);
        plate.setEnabled(surfaceMaterial != 0);
        stylePlate.setBackground(plate);
        title = styleLabel(context);
        neighborTitle = styleLabel(context);
        neighborTitle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        neighborTitle.setVisibility(INVISIBLE);
        status = PaletteAppearance.label(context, 10);
        status.setTextColor(PaletteAppearance.MUTED);
        status.setEllipsize(TextUtils.TruncateAt.END);
        presets = new PalettePresets(context, id -> {
            if (state != Page.PAD) return;
            int before = synchronizedValues;
            if (host.chooseStyle(id)) haptics.selection(presets);
            if (synchronizedValues == before) syncValues();
        });
        presets.setFeedback(this::showPagePosition);
        presets.setComparison(() -> {
            boolean accepted = state == Page.PAD && host.showOriginalComparison(true);
            if (accepted) {
                previewStatus = "原图对比";
                showPreviewStatus();
            }
            return accepted;
        }, () -> {
            host.showOriginalComparison(false);
            syncValues();
        });
        for (View view : new View[]{header, back, stylePlate, neighborTitle, title, status, presets})
            scene.addView(view, atOrigin(0, 0));
        if (host.simplifiedVideo()) {
            header.setVisibility(GONE);
            return;
        }
        if (settingsAction != null) {
            panelSettings = settingsButton();
            scene.addView(panelSettings, atOrigin(0, 0));
        }
        pad = new PalettePad(context, this, haptics, this::fadeReadout);
        applyPadMaterial();
        strength = new PaletteStyleControls.Strength(context);
        applyTrackMaterial();
        for (View view : new View[]{more, pad, strength}) scene.addView(view, atOrigin(0, 0));
        strength.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser) {
                    int before = host.strength();
                    publish(current(), value);
                    haptics.strength(bar, before, host.strength());
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
    }

    private TextView styleLabel(Context context) {
        TextView label = PaletteAppearance.label(context, 14);
        label.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        label.setTextColor(PaletteAppearance.PAPER);
        label.setShadowLayer(dp(2), 0, dp(1), 0xa0000000);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setPadding(dp(8), 0, dp(8), 0);
        return label;
    }

    private void showPagePosition(float fraction, String primary, String neighbor, boolean moving) {
        boolean candidate = moving && (primary != null || neighbor != null && Math.abs(fraction) > .01f);
        if (tentativeStyle != candidate) {
            tentativeStyle = candidate;
            showPreviewStatus();
        }
        float distance = Math.min(dp(122), getWidth() * .32f);
        setText(title, primary == null ? host.baseStyleName() : primary);
        float alpha = Math.min(1, Math.abs(fraction));
        title.setTranslationX(-fraction * distance);
        title.setAlpha(1 - alpha);
        if (neighbor == null || alpha == 0) {
            neighborTitle.setVisibility(INVISIBLE);
        } else {
            setText(neighborTitle, neighbor);
            neighborTitle.setTranslationX((Math.signum(fraction) - fraction) * distance);
            neighborTitle.setAlpha(alpha);
            neighborTitle.setVisibility(VISIBLE);
        }
    }

    private void positionScene(Bounds bounds) {
        int w = bounds.width(), h = bounds.height();
        boolean side = placement.side;
        int tap = dp(48);
        if (state == Page.QUIET) {
            locate(back, w - tap / 2, tap / 2, tap, tap, w, h);
            locate(status, w / 2, tap / 2, dp(118), dp(25), w, h);
            return;
        }
        if (!moveShutter) {
            // A compact OEM ancestor can prevent safely moving the shutter. Leave its whole row/column free.
            if (side) w = Math.min(w, placement.shutter.left - bounds.left - dp(4));
            else h = Math.min(h, placement.shutter.top - bounds.top - dp(4));
        }
        float padX = side ? .82f : moveShutter && shutterPosition == 2 ? .83f : .5f;
        int edge = Math.min(dp(160), Math.round(side ? h * .34f : w * .375f));
        edge = Math.min(edge, Math.round(h * (side ? .36f : .195f)));
        int padY = side ? h / 2 : Math.round(h * .817f);
        if (side && moveShutter && shutterPosition == 2) padX = .65f;
        int padCx = Math.round(w * padX);
        int pageX = side ? Math.round(w * .44f) : w / 2;
        int pageY = side ? h - tap / 2 : Math.min(Math.round(h * .712f), padY - edge / 2 - tap / 2);
        int headerY = Math.max(tap / 2, Math.round(h * .055f));
        // Small and landscape viewports keep the footer within the usable inset.
        padY = Math.min(padY, h - tap - edge / 2);
        int headerW = Math.min(w - 2 * tap, dp(getResources().getConfiguration().fontScale > 1.3f ? 248 : 215));
        locate(header, w / 2, headerY, headerW, tap, w, h);
        locate(back, side ? w - tap / 2 - dp(4) : Math.round(w * (shutterPosition == 1 ? .89f : .11f)),
                side ? Math.round(h * (shutterPosition == 1 ? .89f : .11f)) : Math.round(h * .78f), tap, tap, w, h);
        int nameWidth = Math.min(w * 5 / 9, dp(178));
        int titleHeight = Math.max(dp(21), title.getLineHeight() + dp(2));
        int statusHeight = Math.max(dp(15), status.getLineHeight() + dp(2));
        int plateHeight = titleHeight + statusHeight + dp(8);
        int plateBottom = pageY - dp(15);
        int titleY = plateBottom - plateHeight + dp(4) + titleHeight / 2;
        locate(stylePlate, pageX, plateBottom - plateHeight / 2, nameWidth, plateHeight, w, h);
        locate(title, pageX, titleY, nameWidth, titleHeight, w, h);
        locate(neighborTitle, pageX, titleY, nameWidth, titleHeight, w, h);
        locate(status, pageX, plateBottom - dp(4) - statusHeight / 2, nameWidth, statusHeight, w, h);
        locate(presets, pageX, pageY, presets.railWidth(w, side), tap, w, h);
        if (pad != null) {
            locate(more, side ? tap / 2 : w - tap / 2, headerY, tap, tap, w, h);
            if (panelSettings != null) {
                panelSettings.setVisibility(side ? GONE : VISIBLE);
                if (!side) locate(panelSettings, tap / 2, headerY, tap, tap, w, h);
            }
            locate(pad, padCx, padY, edge, edge, w, h);
            locate(strength, padCx, padY + edge / 2 + tap / 2, Math.min(Math.min(w, dp(145)), 2 * Math.min(padCx, w - padCx)), tap, w, h);
        }
    }

    private static void locate(View view, int x, int y, int width, int height, int maxX, int maxY) {
        int left = Math.max(0, Math.min(maxX - width, x - width / 2));
        int top = Math.max(0, Math.min(maxY - height, y - height / 2));
        position(view, new Bounds(left, top, left + width, top + height), 0, 0);
    }

    private void buildOptions() {
        Context context = getContext();
        LinearLayout column = column(context);
        column.setGravity(Gravity.CENTER);
        FrameLayout heading = new FrameLayout(context);
        boolean texturePage = state == Page.TEXTURE;
        anchor(heading, icon(Mark.BACK, texturePage ? "返回风格选项" : "返回调色板",
                () -> navigate(texturePage ? Page.OPTIONS : Page.PAD)), 48, 48, Gravity.LEFT, 4, 0);
        if (texturePage) {
            PaletteStyleTabs tabs = new PaletteStyleTabs(context, next -> {
                if (next == 0) navigate(Page.PAD);
            });
            tabs.setSelected(1);
            anchor(heading, tabs, 122, 48, Gravity.CENTER, 0, 0);
        } else {
            TextView headingTitle = PaletteAppearance.label(context, 15);
            headingTitle.setText("风格选项");
            anchor(heading, headingTitle, 110, 48, Gravity.CENTER, 0, 0);
        }
        column.addView(heading, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)));
        if (state == Page.TEXTURE) {
            reset = icon(Mark.RESET, "还原原厂柔光", this::resetCurrentPage);
            anchor(heading, reset, 48, 48, Gravity.RIGHT, 4, 0);
            column.addView(buildTextures());
        } else {
            optionColumns = placement.side ? 3 : 2;
            LinearLayout actions = column(context);
            actions.setPadding(dp(8), 0, dp(8), dp(8));
            addOption(actions, "质感", () -> navigate(Page.TEXTURE));
            addOption(actions, "专业调色", () -> navigate(Page.PROFESSIONAL));
            if (settingsAction != null && placement.side) addOption(actions, "相机界面设置", this::openSettings);
            if (qualityAction != null) addOption(actions, "高级画质", qualityAction);
            if (diagnosticsAction != null) addOption(actions, "相机诊断", diagnosticsAction);
            if (geometry.canGiveHapticFeedback() && !host.simplifiedVideo()) {
                addOption(actions, "收起辅助控制", () -> {
                    if (geometry.canGiveHapticFeedback() && !host.preparing() && !host.previewUnavailable()) navigate(Page.QUIET);
                });
                addOption(actions, automaticQuiet ? "关闭闲置自动收起" : "闲置 10 秒自动收起", () -> {
                    automaticQuiet = !automaticQuiet;
                    navigate(Page.PAD);
                });
            }
            optionHeight = 56 + actions.getChildCount() * optionRowHeight();
            column.addView(actions);
            if (!moveShutter && !host.simplifiedVideo()) {
                TextView hint = PaletteAppearance.label(context, 11);
                hint.setText("当前原厂触控区域仅支持原位快门");
                column.addView(hint, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(32)));
                optionHeight += 32;
            }
        }
        android.widget.ScrollView scroller = new android.widget.ScrollView(context);
        scroller.setFillViewport(true);
        scroller.addView(column);
        page = scroller;
    }

    private void addOption(LinearLayout actions, String label, Runnable click) {
        LinearLayout row = actions.getChildCount() == 0 ? null : (LinearLayout) actions.getChildAt(actions.getChildCount() - 1);
        if (row == null || row.getChildCount() == optionColumns) {
            row = new LinearLayout(getContext());
            row.setWeightSum(optionColumns);
            actions.addView(row, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(optionRowHeight())));
        }
        View button = textButton(label, 0xff2b3a31, click);
        LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1);
        cell.setMargins(dp(2), 0, dp(2), 0);
        row.addView(button, cell);
    }

    private int optionRowHeight() {
        return getResources().getConfiguration().fontScale > 1.3f ? 64 : 48;
    }

    private View buildTextures() {
        Context context = getContext();
        LinearLayout column = column(context);
        column.setGravity(Gravity.CENTER);
        textureNote = PaletteAppearance.label(context, 9);
        column.addView(textureNote, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(18)));
        textureChoices = new LinearLayout(context);
        textureChoices.setGravity(Gravity.CENTER);
        String[] labels = {"标准", "黑柔", "白柔"};
        textureCards = new View[labels.length];
        textureImages = new ImageView[labels.length];
        for (int mode = 0; mode < labels.length; mode++) {
            final int value = mode;
            LinearLayout card = column(context);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setContentDescription("原厂柔光 " + labels[mode]);
            ImageView thumbnail = new ImageView(context);
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbnail.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            StateListDrawable rim = new StateListDrawable();
            rim.addState(new int[]{android.R.attr.state_selected},
                    PaletteAppearance.rounded(context, PaletteAppearance.PAPER, 11));
            rim.addState(new int[0], PaletteAppearance.rounded(context, 0x607d746b, 11));
            FrameLayout thumbFrame = new FrameLayout(context);
            thumbFrame.setDuplicateParentStateEnabled(true);
            thumbFrame.setBackground(rim);
            thumbFrame.setPadding(dp(2), dp(2), dp(2), dp(2));
            FrameLayout face = PaletteAppearance.thumbnailFrame(context, 0xff282422, 9);
            face.addView(thumbnail, atOrigin(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            thumbFrame.addView(face, atOrigin(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            card.addView(thumbFrame, new LinearLayout.LayoutParams(dp(52), dp(52)));
            TextView label = PaletteAppearance.label(context, 10);
            label.setText(labels[mode]);
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            card.addView(label, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(17)));
            card.setFocusable(true);
            card.setOnClickListener(view -> chooseTexture(value));
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(dp(56), dp(70));
            cell.leftMargin = cell.rightMargin = dp(4);
            textureChoices.addView(card, cell);
            textureCards[mode] = card;
            textureImages[mode] = thumbnail;
        }
        column.addView(textureChoices);
        refreshArtwork();
        return column;
    }

    private void chooseTexture(int mode) {
        host.chooseTexture(mode);
        markTexture(host.texture());
    }

    private void markTexture(int value) {
        if (textureCards == null) return;
        textureChoices.setVisibility(value < 0 ? View.GONE : View.VISIBLE);
        setText(textureNote, value < 0 ? "原厂柔光由相机控制" : "柔光参考样片");
        reset.setEnabled(value >= 0);
        for (int mode = 0; mode < textureCards.length; mode++) textureCards[mode].setSelected(mode == value);
    }

    private void resetCurrentPage() {
        if (state == Page.TEXTURE) chooseTexture(0);
        else host.resetStyle();
        syncValues();
    }

    private void fadeReadout(float progress, boolean settled) {
        if (numbers == null) return;
        numbers.setTranslationY(-dp(3) * progress);
        numbers.setAlpha(.88f + .12f * progress);
    }

    private void refreshArtwork() {
        if (pad != null) pad.style(host.styleId(), host.strength());
        if (textureImages != null) {
            for (int i = 0; i < textureImages.length; i++) textureImages[i].setImageBitmap(PaletteStyleArt.texture(i));
        }
    }

    private void buildProfessional() {
        advancedView = new PaletteAdvanced(this, () -> navigate(Page.OPTIONS), () -> navigate(Page.CLOSED),
                qualityAction, host.hasRecipes() ? () -> host.recipes(getContext(), this::refresh) : null);
        page = advancedView;
    }

    private static LinearLayout column(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private View textButton(String label, int fill, Runnable action) {
        TextView text = PaletteAppearance.label(getContext(), 13);
        text.setSingleLine(false);
        text.setMaxLines(2);
        text.setText(label);
        text.setTextColor(PaletteAppearance.PAPER);
        text.setBackground(PaletteAppearance.touch(getContext(), fill, 16));
        text.setFocusable(true);
        View target = PaletteElasticPress.wrap(text);
        target.setOnClickListener(view -> action.run());
        target.setContentDescription(label);
        return target;
    }

    private int dp(int value) { return PaletteAppearance.dp(getContext(), value); }

    private void anchor(FrameLayout parent, View view, int width, int height,
                        int gravity, int side, int edge) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(width), dp(height), gravity);
        if ((gravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT) lp.rightMargin = dp(side);
        else lp.leftMargin = dp(side);
        if ((gravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM) lp.bottomMargin = dp(edge);
        else lp.topMargin = dp(edge);
        parent.addView(view, lp);
    }

    static View icon(Context context, Mark mark, String text, Runnable action) {
        View target = PaletteElasticPress.wrap(PaletteAppearance.icon(context, mark, text));
        target.setOnClickListener(view -> action.run());
        return target;
    }

    private View icon(Mark mark, String text, Runnable action) { return icon(getContext(), mark, text, action); }

    @Override public ColorParams current() { return host.params(); }

    @Override public void submit(ColorParams next) { publish(next, host.strength()); }

    void resetAdjustments() { submit(ColorParams.neutral()); }

    private void publish(ColorParams next, int percent) {
        if (!open() || !host.previewSupported()) {
            refresh();
            return;
        }
        if (next.equals(current()) && percent == host.strength()) return;
        int before = synchronizedValues;
        host.publish(next, percent);
        // Candy or the pending-atlas path can synchronously refresh the dock from publish.
        if (synchronizedValues == before) syncValues();
    }

    /** Recipe and binding updates do not move the OEM view tree. */
    public void syncValues() {
        synchronizedValues++;
        trigger.setSelected(open() || host.activeLook());
        if (presets != null) {
            presets.update(host.styleId(), host.baseStyleName(), host.comparisonSupported());
        }
        if (status != null) {
            previewStatus = presets != null && presets.comparing() ? "原图对比" : host.previewUnavailable() ? "预览未应用"
                    : host.temporarySession() && (!host.motionPreview() || !host.motionDirect()) ? "锁屏 · 仅预览"
                    : host.motionPreview() ? (host.motionCopyEnabled() && host.activeLook()
                            ? host.preparing() ? "实况 · 更新中" : host.motionDirect() ? "实况 · 直接保存" : "实况 · 调色副本"
                            : "实况 · 仅预览")
                    : presets != null && host.preparing() ? "预览更新中"
                    : host.captureReady() ? "" : "仅预览";
            showPreviewStatus();
        }
        if (pad != null) {
            ColorParams params = current();
            pad.style(host.styleId(), host.strength());
            if (sampledPadX != params.padX() || sampledPadY != params.padY()) {
                sampledPadX = params.padX();
                sampledPadY = params.padY();
                pad.invalidate();
            }
            numbers.update(params, host.strength());
        }
        if (strength != null && strength.getProgress() != host.strength()) strength.setProgress(host.strength());
        if (state == Page.TEXTURE && textureCards != null) markTexture(host.texture());
        if (advancedView != null) advancedView.syncValues();
    }

    private void showPreviewStatus() {
        String text = previewStatus;
        if (tentativeStyle && (text.isEmpty() || text.equals("仅预览"))) {
            text = text.isEmpty() ? "候选风格" : "候选风格 · 仅预览";
        }
        setText(status, text);
        status.setVisibility(text.isEmpty() ? GONE : VISIBLE);
    }

    private static void setText(TextView view, String value) {
        if (!TextUtils.equals(view.getText(), value)) view.setText(value);
    }

    public void setSettingsAction(Runnable action) {
        settingsAction = action;
        if (settings != null) return;
        settings = settingsButton();
        settings.setVisibility(INVISIBLE);
        addView(settings, atOrigin(0, 0));
        if (placement != null && placement.settings != null) {
            position(settings, placement.settings);
            fadeShortcut(settings, frame.visibility);
        }
    }

    private View settingsButton() {
        return icon(Mark.SETTINGS, "打开 Phoenix GR 设置", this::openSettings);
    }

    boolean temporarySession() { return host.temporarySession(); }

    void openSettings() {
        if (host.temporarySession() || !geometry.canGiveHapticFeedback()) return;
        try {
            if (settingsAction != null) settingsAction.run();
            else CameraUiOptions.open(activity);
        } catch (android.content.ActivityNotFoundException | SecurityException error) {
            android.widget.Toast.makeText(activity, "无法打开 Phoenix GR 设置", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    public void setQualityAction(Runnable action) { qualityAction = action; }
    public void setDiagnosticsAction(Runnable action) { diagnosticsAction = action; }

    public void setTrackMaterial(int material, int depth) {
        if (trackMaterial == material && trackDepth == depth) return;
        trackMaterial = material;
        trackDepth = depth;
        updatePreviewGlass();
        applyTrackMaterial();
        applyPadMaterial();
    }

    public void setSurfaceMaterial(int material) {
        if (surfaceMaterial == material) return;
        surfaceMaterial = material;
        updatePreviewGlass();
        applyPadMaterial();
        if (stylePlate != null) ((PaletteGlass) stylePlate.getBackground()).setEnabled(material != 0);
        if (readoutRim != null) readoutRim.setEnabled(material != 0);
        invalidate();
    }

    private int rimOpacity() { return surfaceMaterial == 0 ? 0 : surfaceMaterial == 1 ? 155 : 255; }

    private void applyPadMaterial() {
        if (pad != null) pad.setMaterial(rimOpacity(), surfaceMaterial == 2 ? trackDepth : 0);
    }

    private void applyTrackMaterial() {
        if (strength == null) return;
        strength.setTrackGlass(trackMaterial < 0 ? PaletteGlass.standardEnabled(getContext()) : trackMaterial == 1);
        strength.setTrackRefraction(trackDepth);
    }

    void setStandardGlass(boolean enabled) {
        PaletteGlass.setStandardEnabled(getContext(), enabled);
        if (strength != null && trackMaterial < 0) strength.setTrackGlass(enabled);
        if (page != null && page.getBackground() instanceof PaletteGlass)
            ((PaletteGlass) page.getBackground()).setEnabled(enabled);
    }

    static String signed(float value) {
        int display = Math.round(value * 100);
        return display > 0 ? "+" + display : Integer.toString(display);
    }

}
