package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.function.IntConsumer;

/** Fixed, tappable return-to-top label above the Addon's own moving settings rows. */
public final class LocalGlassHeader extends FrameLayout {
    static final String SOURCE = "phoenix/palette/r2/optics/settings-backdrop.agsl";
    private final ScrollView rows;
    private final TextView heading;
    private final String title;
    private final boolean dark;
    private final IntConsumer thermal = this::thermal;
    private final LocalGlassDeadline deadline = new LocalGlassDeadline(this::load);
    private final LocalGlassTrace trace = new LocalGlassTrace("settings-title");
    private final GradientDrawable softwareSurface;
    private Layer layer;
    private RuntimeShader program;
    private int mode = 2, depth = 100;
    private boolean watching, hot, slow, unavailable;
    private String failureState;

    public LocalGlassHeader(Context context, ScrollView rows, String title) {
        super(context);
        this.rows = rows;
        this.title = title;
        dark = PhoenixUi.dark(context);
        softwareSurface = surface(false);
        addView(rows, new LayoutParams(-1,-1));
        heading = new TextView(context);
        heading.setSingleLine(true);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        heading.setTextSize(16);
        heading.setTextColor(dark ? 0xfff1f7f3 : 0xff17271e);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(dp(16), dp(4), dp(16), dp(4));
        heading.setMinHeight(dp(48));
        heading.setContentDescription(title + "，回到顶部");
        heading.setOnClickListener(v -> {
            if (ValueAnimator.areAnimatorsEnabled()) rows.smoothScrollTo(0, 0);
            else rows.scrollTo(0, 0);
        });
        LayoutParams place = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        place.topMargin = dp(4);
        place.setMarginStart(dp(12));
        addView(heading, place);
        setOnApplyWindowInsetsListener((view,insets) -> {
            int top = dp(4) + insets.getInsets(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout()).top;
            if (place.topMargin != top) {
                place.topMargin = top;
                heading.setLayoutParams(place);
            }
            return insets;
        });
        heading.setVisibility(INVISIBLE);
        rows.setOnScrollChangeListener((View v, int x, int y, int oldX, int oldY) -> sync());
        appearance();
    }

    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }

    public void setMaterial(int mode, int depth) {
        if (this.mode == mode && this.depth == depth) return;
        if (this.mode != mode) {
            releaseLayer();
            program = null;
        }
        this.mode = mode;
        this.depth = depth;
        unavailable = false;
        sync();
    }

    private void sync() {
        boolean visible = isAttachedToWindow() && getWindowVisibility() == VISIBLE
                && rows.getScrollY() >= heading.getHeight() + dp(18) && heading.getHeight() > 0;
        int next = visible ? VISIBLE : INVISIBLE;
        if (heading.getVisibility() != next) heading.setVisibility(next);
        boolean opt = visible && mode == 2 && !unavailable && isHardwareAccelerated() && Build.VERSION.SDK_INT >= 33;
        if (opt && !watching) {
            watching = true;
            hot = LocalGlassThermal.watch(this, thermal) >= PowerManager.THERMAL_STATUS_MODERATE;
            deadline.start(this);
        } else if (!opt && watching) {
            LocalGlassThermal.unwatch(thermal);
            deadline.stop();
            watching = hot = slow = false;
        }
        if (!opt || hot || slow) releaseLayer();
        else if (layer == null && !unavailable) {
            try {
                // Hide or shed the drawable layer without compiling the same program on return.
                if (program == null) program = PaletteLensOptics.compileLens(PaletteLensOptics.readAsset(getContext(), SOURCE));
                layer = new Layer(program);
            }
            catch (IOException | RuntimeException | LinkageError e) {
                unavailable = true;
                failureState = "shader-unavailable";
                LocalGlassThermal.unwatch(thermal);
                deadline.stop();
                watching = hot = slow = false;
                Log.w("PhoenixPaletteOptics", "Settings scroll backdrop unavailable", e);
            }
        }
        if (!visible) trace.record(this, "hidden", mode, depth, watching, slow, isHardwareAccelerated());
        appearance();
        invalidate();
    }

    private void thermal(int state) {
        boolean next = state >= PowerManager.THERMAL_STATUS_MODERATE;
        if (!watching || hot == next) return;
        hot = next;
        sync();
    }

    private void load(boolean limited) {
        if (!watching || slow == limited) return;
        slow = limited;
        sync();
    }

    private int finish = -1;
    private void appearance() {
        int next = layer != null ? 3 : hot ? 4 : slow ? 5 : mode == 0 ? 0 : mode == 1 ? 1 : 2;
        if (finish == next) return;
        finish = next;
        heading.setText(title);
        if (layer != null) heading.setBackground(null);
        else heading.setBackground(surface(mode == 0));
    }

    private GradientDrawable surface(boolean solid) {
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(dark ? solid ? 0xff213028 : 0xf0213028 : solid ? 0xfff4f8f5 : 0xeff4f8f5);
        surface.setCornerRadius(dp(32));
        surface.setStroke(dp(1), dark ? 0xff496355 : 0xffd4e0d8);
        return surface;
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        sync();
    }

    @Override protected boolean drawChild(Canvas canvas, View child, long time) {
        if (child == heading) {
            boolean hardware = canvas.isHardwareAccelerated();
            if (layer != null && hardware) {
                try {
                    if (layer.draw(canvas, time)) {
                        trace.record(this, "local-rows-submitted", mode, depth, watching, slow, true);
                    }
                } catch (RuntimeException | LinkageError e) {
                    releaseLayer();
                    program = null;
                    unavailable = true;
                    failureState = "effect-bind-failed";
                    sync();
                    Log.w("PhoenixPaletteOptics", "Settings title effect could not bind its source", e);
                }
            } else if (layer != null) {
                softwareSurface.setBounds(heading.getLeft(), heading.getTop(), heading.getRight(), heading.getBottom());
                softwareSurface.draw(canvas);
            }
            if (layer == null || !hardware) {
                String state = mode == 0 ? "solid" : mode == 1 ? "light" : hot ? "thermal"
                        : slow ? "deadline" : unavailable ? failureState : !hardware ? "canvas-software"
                        : !isHardwareAccelerated() ? "view-software" : "api-unavailable";
                trace.record(this, state, mode, depth, watching, slow, hardware);
            }
        }
        return super.drawChild(canvas, child, time);
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (heading != null) sync();
    }

    @Override protected void onDetachedFromWindow() {
        if (watching) LocalGlassThermal.unwatch(thermal);
        deadline.stop();
        watching = hot = slow = unavailable = false;
        releaseLayer();
        program = null;
        appearance();
        trace.record(this, "detached", mode, depth, false, false, isHardwareAccelerated());
        super.onDetachedFromWindow();
    }

    private void releaseLayer() {
        if (layer != null) layer.close();
        layer = null;
    }

    @android.annotation.TargetApi(33)
    private final class Layer {
        private final RenderNode region = new RenderNode("Phoenix settings title backdrop");
        private final RuntimeShader shader;
        private final float density;
        private int left = -1, top, width, height, appliedDepth = -1;
        Layer(RuntimeShader program) {
            shader = program;
            density = getResources().getDisplayMetrics().density;
            shader.setFloatUniform("density", density);
            shader.setFloatUniform("dark", new float[]{dark ? 1 : 0});
        }

        boolean draw(Canvas canvas, long time) {
            int x = heading.getLeft(), y = heading.getTop(), w = heading.getWidth(), h = heading.getHeight();
            if (w == 0 || h == 0) return false;
            boolean geometry = !region.hasDisplayList() || x != left || y != top || w != width || h != height;
            if (geometry) {
                left = x; top = y; width = w; height = h;
                recordSource(x,y,w,h,time);
                shader.setFloatUniform("size", (float)w,(float)h);
            }
            if (geometry || appliedDepth != depth) {
                appliedDepth = depth;
                shader.setFloatUniform("depth", 7f * density * depth / 100f);
                region.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "uRail"));
            }
            canvas.drawRenderNode(region);
            return true;
        }
        private void recordSource(int x,int y,int w,int h,long time) {
            region.setPosition(x,y,x+w,y+h);
            RecordingCanvas recording = region.beginRecording(w,h);
            try {
                recording.translate(-x,-y);
                // A second reference to the child's existing HWUI display list. The parent
                // drew this same ScrollView first. No View bitmap or second row traversal.
                LocalGlassHeader.super.drawChild(recording, rows, time);
            } finally { region.endRecording(); }
        }
        void close() {
            region.setRenderEffect(null);
            region.discardDisplayList();
        }
    }
}
