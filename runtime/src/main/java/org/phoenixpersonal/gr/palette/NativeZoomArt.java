package org.phoenixpersonal.gr.palette;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.View;
import java.util.WeakHashMap;

/** Settling movement for the selected OEM zoom label, in its original drawing space. */
public final class NativeZoomArt {
    private static final WeakHashMap<View, NativeZoomArt> LABELS = new WeakHashMap<>();
    private final PaletteSpring roll = new PaletteSpring(0, .006);
    private float ratio = Float.NaN;
    private double target;
    private String text;
    private long stamp;

    private NativeZoomArt() {}

    private static NativeZoomArt active(View view) {
        if (!view.isSelected() || !NativeControlMotion.mounted(view)) {
            LABELS.remove(view);
            return null;
        }
        NativeZoomArt art = LABELS.get(view);
        if (art == null) LABELS.put(view, art = new NativeZoomArt());
        return art;
    }

    public static void changed(View view, String text, float ratio) {
        NativeZoomArt art = active(view);
        if (art == null || text == null || text.isEmpty() || !Float.isFinite(ratio) || ratio <= 0) return;
        if (art.text != null && !text.equals(art.text) && art.ratio != ratio
                && ValueAnimator.areAnimatorsEnabled() && NativeControlMotion.controlEnabled(view)) {
            art.advance(view);
            art.target = Math.max(art.roll.value()-1, Math.min(art.roll.value()+1,
                    art.target-Math.signum(ratio-art.ratio)));
            art.roll.retarget(art.target);
            view.invalidate();
        }
        art.text = text;
        art.ratio = ratio;
    }

    public static int draw(View view, Canvas canvas) {
        NativeZoomArt art = active(view);
        if (art == null || art.roll.settled()) return 0;
        art.advance(view);
        if (art.roll.settled()) return 0;
        float density = view.getResources().getDisplayMetrics().density;
        int save = canvas.save();
        canvas.translate(0, (float)(art.roll.value()-art.target) * Math.min(4 * density, view.getHeight() * .08f));
        return save;
    }

    private void advance(View view) {
        long now = SystemClock.uptimeMillis();
        if (now-stamp > 250 || !ValueAnimator.areAnimatorsEnabled() || !NativeControlMotion.controlEnabled(view))
            roll.jump(target);
        else roll.advance(Math.max(0, now-stamp) / 1000d);
        stamp = now;
    }

    /** Schedule the next motion frame after the native label has completed its draw. */
    public static void finish(View view, Canvas ignored) {
        NativeZoomArt art = LABELS.get(view);
        if (art != null && !art.roll.settled()) view.postInvalidateOnAnimation();
    }
}
