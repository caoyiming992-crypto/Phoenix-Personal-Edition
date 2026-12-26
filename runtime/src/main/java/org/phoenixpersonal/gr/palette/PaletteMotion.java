package org.phoenixpersonal.gr.palette;

import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.View;

/** One retargetable progress for the camera palette reveal. Use from the view thread. */
public final class PaletteMotion {
    public interface Update {
        void onMotion(float progress, boolean settled);
    }

    private final View owner;
    private final PaletteSpring spring;
    private final Choreographer clock;
    private final Choreographer.FrameCallback frame = this::step;
    private final float maxProgress;
    private Update update;
    private float target;
    private boolean pending;
    private long previousNanos;

    public PaletteMotion(View frameOwner, boolean initiallyOpen, Update update) {
        this(frameOwner, initiallyOpen ? 1 : 0, 1, update);
    }

    PaletteMotion(View frameOwner, float initial, float maximum, Update update) {
        this(frameOwner, initial, maximum, PaletteSpring.DEFAULT_FREQUENCY, update);
    }

    PaletteMotion(View frameOwner, float initial, float maximum, double frequency, Update update) {
        owner = frameOwner;
        clock = Choreographer.getInstance();
        spring = new PaletteSpring(initial, .002, frequency);
        target = initial;
        maxProgress = maximum;
        this.update = update;
    }

    public void setOpen(boolean open) { setTarget(open ? 1 : 0); }

    public void jumpTo(boolean open) { jumpTo(open ? 1 : 0); }

    void setTarget(float next) {
        if (update == null) return;
        if (!canAnimate()) {
            jumpTo(next);
            return;
        }
        if (target == next) return;
        long now = SystemClock.uptimeMillis() * 1_000_000L;
        if (pending) now = Math.max(now, previousNanos);
        if (pending) spring.advance(PaletteSpring.elapsedSeconds(now, previousNanos));
        previousNanos = now;
        target = next;
        spring.retarget(next);
        if (!pending && !spring.settled()) {
            postFrame();
        }
    }

    private void jumpTo(float next) {
        if (update == null) return;
        stop();
        target = next;
        spring.jump(next);
        update.onMotion(next, true);
    }

    public void dispose() {
        stop();
        update = null;
    }

    public static int interpolate(int closed, int expanded, float progress) {
        return Math.round(closed + (expanded - closed) * progress);
    }

    private void stop() {
        if (pending) clock.removeFrameCallback(frame);
        pending = false;
    }

    private void postFrame() {
        pending = true;
        clock.postFrameCallback(frame);
    }

    private void step(long frameTimeNanos) {
        if (update == null || !pending) return;
        pending = false;
        if (!canAnimate()) {
            jumpTo(target);
            return;
        }
        spring.advance(PaletteSpring.elapsedSeconds(frameTimeNanos, previousNanos));
        previousNanos = Math.max(frameTimeNanos, previousNanos);
        update.onMotion((float) Math.max(0, Math.min(maxProgress, spring.value())), spring.settled());
        if (update != null && !pending && !spring.settled()) postFrame();
    }

    private boolean canAnimate() {
        return owner.isAttachedToWindow() && owner.getWindowVisibility() == View.VISIBLE
                && ValueAnimator.areAnimatorsEnabled();
    }
}
