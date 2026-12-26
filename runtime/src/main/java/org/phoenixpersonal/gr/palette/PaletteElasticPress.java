package org.phoenixpersonal.gr.palette;

import android.view.View;
import android.widget.FrameLayout;

/** Native button ownership and accessibility stay on the untransformed outer view. */
final class PaletteElasticPress extends FrameLayout {
    private final PaletteMotion motion;

    static View wrap(View artwork) { return new PaletteElasticPress(artwork); }

    private PaletteElasticPress(View artwork) {
        super(artwork.getContext());
        setContentDescription(artwork.getContentDescription());
        setFocusable(true);
        setClickable(true);
        artwork.setClickable(false);
        artwork.setFocusable(false);
        artwork.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(artwork, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        motion = new PaletteMotion(this, false, (progress, settled) -> {
            artwork.setScaleX(1 - .08f * progress);
            artwork.setScaleY(1 - .08f * progress);
        });
    }

    @Override public void setPressed(boolean pressed) {
        super.setPressed(pressed);
        if (motion != null) motion.setOpen(pressed);
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE && motion != null) {
            super.setPressed(false);
            motion.jumpTo(false);
        }
    }

    @Override protected void onDetachedFromWindow() {
        super.setPressed(false);
        motion.jumpTo(false);
        super.onDetachedFromWindow();
    }

    @Override public CharSequence getAccessibilityClassName() { return "android.widget.Button"; }
}
