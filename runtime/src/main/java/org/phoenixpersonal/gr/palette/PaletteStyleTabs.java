package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.RippleDrawable;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.IntConsumer;

/** Native tab targets with a single painted selection underneath both labels. */
final class PaletteStyleTabs extends LinearLayout {
    private static final int FIRST = 0;
    private static final int SECOND = 1;
    private static final int TARGET_DP = 48;
    private static final int TRACK_HEIGHT_DP = 36;
    private static final int LENS_INSET_DP = 3;
    private static final int TRACK = 0xe51b1a1a;
    private static final int TRACK_SOLID = 0xff171616;

    private final RectF track = new RectF();
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final PaletteGlass lens;
    private final PaletteMotion motion;
    private final int lensInset;
    private PaletteLensOptics optics;
    private boolean opticsAttempted;
    private boolean standardGlass;
    private float firstCenter;
    private float secondCenter;
    private float progress;
    private int selected = FIRST;

    PaletteStyleTabs(Context context, IntConsumer changed) {
        super(context);
        setOrientation(HORIZONTAL);
        setWillNotDraw(false);
        setMinimumHeight(dp(TARGET_DP));
        setMinimumWidth(dp(2 * TARGET_DP));
        lensInset = dp(LENS_INSET_DP);
        lens = PaletteGlass.tabLens(context);
        setStandardGlass(PaletteGlass.standardEnabled(context));
        addView(tab(context, "调色板", FIRST, changed), new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        addView(tab(context, "质感", SECOND, changed), new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        getChildAt(FIRST).setSelected(true);
        motion = new PaletteMotion(this, false, (position, settled) -> {
            progress = position;
            invalidate();
        });
    }

    private TextView tab(Context context, String title, int page, IntConsumer changed) {
        TextView label = new TextView(context) {
            @Override public CharSequence getAccessibilityClassName() { return "android.widget.Button"; }
        };
        label.setText(title);
        label.setGravity(Gravity.CENTER);
        label.setTextSize(13);
        label.setSingleLine(true);
        label.setIncludeFontPadding(false);
        label.setTextColor(new ColorStateList(new int[][] {
                {android.R.attr.state_pressed}, {android.R.attr.state_selected}, {}
        }, new int[] {PaletteAppearance.PAPER, PaletteAppearance.PAPER, PaletteAppearance.MUTED}));
        label.setBackground(new RippleDrawable(ColorStateList.valueOf(0x1af4efea), null,
                PaletteAppearance.rounded(context, Color.WHITE, 16)));
        label.setFocusable(true);
        label.setOnClickListener(view -> {
            if (page != selected) changed.accept(page);
        });
        return label;
    }

    void setSelected(int page) {
        if (page != FIRST && page != SECOND) throw new IllegalArgumentException("Unknown style tab " + page);
        if (selected == page) return;
        getChildAt(selected).setSelected(false);
        selected = page;
        getChildAt(selected).setSelected(true);
        if (isShown()) motion.setOpen(page == SECOND);
        else motion.jumpTo(page == SECOND);
    }

    void setStandardGlass(boolean enabled) {
        standardGlass = enabled;
        trackPaint.setColor(enabled ? TRACK : TRACK_SOLID);
        lens.setEnabled(enabled);
        prepareOptics();
        invalidate();
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        View first = getChildAt(FIRST);
        View second = getChildAt(SECOND);
        firstCenter = (first.getLeft() + first.getRight()) * .5f;
        secondCenter = (second.getLeft() + second.getRight()) * .5f;
        int topEdge = Math.max(0, (getHeight() - dp(TRACK_HEIGHT_DP)) / 2);
        track.set(0, topEdge, getWidth(), getHeight() - topEdge);
        int width = Math.max(0, Math.min(first.getWidth(), second.getWidth()) - 2 * lensInset);
        int height = Math.max(0, getHeight() - 2 * (topEdge + lensInset));
        lens.setBounds(0, 0, width, height);
        prepareOptics();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float center = firstCenter + (secondCenter - firstCenter) * progress;
        int lensWidth = lens.getBounds().width();
        float lensLeft = center - lensWidth * .5f;
        if (standardGlass && optics != null && canvas.isHardwareAccelerated()
                && optics.draw(canvas, track.top, lensLeft, lensInset, lensWidth, lens.getBounds().height())) return;
        float radius = track.height() * .5f;
        canvas.drawRoundRect(track, radius, radius, trackPaint);
        int saved = canvas.save();
        canvas.translate(lensLeft, track.top + lensInset);
        lens.draw(canvas);
        canvas.restoreToCount(saved);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        prepareOptics();
    }

    private void prepareOptics() {
        if (!standardGlass || !isAttachedToWindow() || !isHardwareAccelerated()) return;
        if (!opticsAttempted) {
            opticsAttempted = true;
            optics = PaletteLensOptics.create(getContext());
        }
        if (optics != null) {
            try {
                optics.setTrackSize((int) track.width(), (int) track.height(), getResources().getDisplayMetrics().density);
            } catch (IllegalArgumentException | LinkageError failure) {
                Log.w("PhoenixPaletteOptics", "Local rail texture unavailable. Using standard glass.", failure);
                optics = null;
            }
        }
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE && motion != null) motion.jumpTo(selected == SECOND);
    }

    @Override protected void onDetachedFromWindow() {
        motion.jumpTo(selected == SECOND);
        optics = null;
        opticsAttempted = false;
        super.onDetachedFromWindow();
    }

    private int dp(int size) { return PaletteAppearance.dp(getContext(), size); }
}
