package org.phoenixpersonal.gr.palette;

import android.os.Build;
import android.view.Display;
import android.view.MotionEvent;
import android.view.View;

/** A display scheduling hint for the palette while it is being drawn or touched. */
final class PaletteRefresh {
    private final View panel;
    private boolean animation;
    private boolean touch;
    private int preference;
    private float applied = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT;

    PaletteRefresh(View panel) {
        this.panel = panel;
    }

    void setPreference(int hz) {
        preference = hz;
        apply();
    }

    void animation(boolean active) {
        if (animation == active) return;
        animation = active;
        apply();
    }

    void touch(int action) {
        if (action == MotionEvent.ACTION_DOWN) {
            touch = true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touch = false;
        } else {
            return;
        }
        apply();
    }

    void clear() {
        animation = false;
        touch = false;
        apply();
    }

    private void apply() {
        if (Build.VERSION.SDK_INT < 35) return;
        float vote = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT;
        if ((animation || touch) && preference != 0) {
            Display display = panel.getDisplay();
            if (display != null) {
                Display.Mode active = display.getMode();
                for (Display.Mode mode : display.getSupportedModes()) {
                    if (mode.getPhysicalWidth() == active.getPhysicalWidth()
                            && mode.getPhysicalHeight() == active.getPhysicalHeight()
                            && Math.abs(mode.getRefreshRate() - preference) < 1f) {
                        vote = mode.getRefreshRate();
                        break;
                    }
                }
            }
        }
        if (vote != applied) {
            panel.setRequestedFrameRate(vote);
            applied = vote;
        }
    }
}
