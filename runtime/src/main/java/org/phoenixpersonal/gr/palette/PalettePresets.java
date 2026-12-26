package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.List;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.color.ColorRecipes;

/** Touch and keyboard pager for the committed live style. The camera owns its preview. */
final class PalettePresets extends View {
    private static final List<ColorRecipe> STYLES = ColorRecipes.palettePresets();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Consumer<String> choose;
    private final float density;
    private int selected = -1, tracking = -1;
    private String externalName, activeId, dragId;
    interface Feedback { void show(float offset, String primary, String neighbor, boolean moving); }

    private final PaletteSpring snap = new PaletteSpring(0, .002);
    private final Runnable frame = this::animateCursor;
    private Feedback feedback;
    private float cursor, downX, downY, dragStart;
    private boolean previewDrag, settling;
    private long frameTime;

    private final int touchSlop;
    private BooleanSupplier beginComparison;
    private Runnable endComparison;
    private boolean available, previewing, consumed;
    private final Runnable hold = () -> {
        if (tracking >= 0 && available && beginComparison.getAsBoolean()) {
            previewing = consumed = true;
            setCursor(selected);
        }
    };

    PalettePresets(Context context, Consumer<String> choose) {
        super(context);
        this.choose = choose;
        density = getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setFocusable(true);
        setClickable(true);
    }

    void setFeedback(Feedback listener) { feedback = listener; }

    private int lastPage() { return STYLES.size() + (externalName == null ? 0 : 1); }

    private String name(int index) {
        if (index > STYLES.size()) return externalName;
        return index == 0 ? "原图" : STYLES.get(index - 1).name;
    }

    private void setCursor(float value) {
        cursor = value;
        if (feedback != null && selected >= 0) {
            int nearest = Math.max(0, Math.min(lastPage(), Math.round(cursor)));
            float offset = cursor - nearest;
            int other = nearest + (int)Math.signum(offset);
            feedback.show(offset, nearest == selected ? null : name(nearest),
                    other < 0 || other > lastPage() || other == nearest ? null : name(other), (tracking >= 0 && !consumed || previewDrag));
        }
        invalidate();
    }

    private void stopSnap() {
        if (settling) removeCallbacks(frame);
        settling = false;
    }

    private void settle() {
        stopSnap();
        if (selected < 0) return;
        if (cursor == selected || !isAttachedToWindow() || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
            setCursor(selected);
            return;
        }
        setCursor(cursor);
        snap.jump(cursor);
        snap.retarget(selected);
        frameTime = android.os.SystemClock.uptimeMillis();
        settling = true;
        postOnAnimation(frame);
    }

    private void animateCursor() {
        if (!settling) return;
        long now = android.os.SystemClock.uptimeMillis();
        snap.advance(Math.min(.05, Math.max(0, now - frameTime) / 1000d));
        frameTime = now;
        setCursor((float)snap.value());
        if (!snap.settled()) postOnAnimation(frame);
        else settling = false;
    }

    void followPreview(float fraction) {
        if (tracking >= 0 || comparing() || selected < 0) return;
        if (!previewDrag) {
            stopSnap();
            dragStart = cursor;
            dragId = activeId;
            previewDrag = true;
        }
        if (!java.util.Objects.equals(dragId, activeId)) return;
        float value = Math.max(selected - 1, Math.min(selected + 1, dragStart + fraction));
        if (value < 0) value *= .14f;
        if (value > lastPage()) value = lastPage() + (value - lastPage()) * .14f;
        if (value != cursor) setCursor(value);
    }

    void finishPreview(int direction) {
        if (!previewDrag) return;
        if (direction != 0 && java.util.Objects.equals(dragId, activeId)) step(direction);
        previewDrag = false;
        settle();
    }

    void setComparison(BooleanSupplier begin, Runnable end) {
        beginComparison = begin;
        endComparison = end;
    }

    boolean comparing() { return previewing; }

    void cancelComparison() {
        removeCallbacks(hold);
        if (previewing) {
            previewing = false;
            endComparison.run();
        }
    }

    void update(String id, String displayName, boolean comparisonAvailable) {
        ColorRecipe style = ColorRecipes.preset(id);
        boolean external = id != null && style == null;
        int next = external ? STYLES.size() + 1 : style == null ? 0 : STYLES.indexOf(style) + 1;
        String nextExternal = external ? displayName : null;
        activeId = id;
        if (next == selected && available == comparisonAvailable && java.util.Objects.equals(externalName, nextExternal)) return;
        externalName = nextExternal;
        boolean first = selected < 0;
        boolean changed = next != selected;
        available = comparisonAvailable;
        if ((changed || !available) && previewing) cancelComparison();
        selected = next;
        if (first || tracking < 0 && !previewDrag && !settling) setCursor(selected);
        else if (changed) {
            if (settling && !previewDrag && tracking < 0) snap.retarget(selected);
            setCursor(cursor);
        }
        setContentDescription("摄影风格分页，" + (selected + 1) + "/" + (lastPage() + 1)
                + "，" + name(selected) + (available ? "，长按比较原图" : ""));
        invalidate();
    }

    int railWidth(int available, boolean landscape) {
        int compact = Math.round(178 * density);
        // Keep the side controls reachable. Give the expanded catalogue up to 11 dp per stop.
        int room = available - Math.round(152 * density);
        int ideal = Math.round(11 * (STYLES.size() + 2) * density);
        return Math.min(available, landscape ? compact : Math.max(compact, Math.min(room, ideal)));
    }

    private float spacing() { return Math.min(15 * density, getWidth() / (lastPage() + 2f)); }
    private float first() { return (getWidth() - lastPage() * spacing()) * .5f; }
    private float index(float x) { return Math.max(0, Math.min(lastPage(), (x - first()) / spacing())); }

    boolean step(int direction) {
        int next = selected + Integer.signum(direction);
        if (next < 0 || next > lastPage() || next == selected) return false;
        choose.accept(next == 0 ? null : STYLES.get(next - 1).id);
        return selected == next;
    }

    @Override protected void onDraw(Canvas canvas) {
        float y = getHeight() * .5f;
        float gx = Math.max(0, Math.min(lastPage(), cursor));
        float start = first(), interval = spacing();
        float railRadius = 8 * density;
        paint.setColor(0xdf202924);
        canvas.drawRoundRect(start - railRadius, y - railRadius, start + lastPage() * interval + railRadius,
                y + railRadius, railRadius, railRadius, paint);
        for (int i = 0; i <= lastPage(); i++) {
            float amount = Math.max(0, 1 - Math.abs(cursor - i));
            paint.setColor(((int)(128 + amount * 116) << 24) | 0xe5efe9);
            canvas.drawCircle(start + i * interval, y, (1.75f + amount * .5f) * density, paint);
        }
        float x = start + cursor * interval;
        float length = (3.2f + Math.abs(gx - Math.round(gx)) * 2.4f) * density;
        float radius = 3.2f * density;
        paint.setColor(PaletteAppearance.ACCENT);
        canvas.drawRoundRect(x - length, y - radius, x + length, y + radius, radius, radius, paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelComparison();
                stopSnap();
                previewDrag = false;
                consumed = false;
                tracking = event.getPointerId(0);
                downX = event.getX();
                downY = event.getY();
                if (available) postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                setCursor(index(event.getX()));
                getParent().requestDisallowInterceptTouchEvent(true);
                break;
            case MotionEvent.ACTION_MOVE:
                int pointer = event.findPointerIndex(tracking);
                if (pointer >= 0) {
                    float x = event.getX(pointer), y = event.getY(pointer);
                    if (Math.abs(x - downX) > touchSlop || Math.abs(y - downY) > touchSlop) cancelComparison();
                    if (!consumed) setCursor(index(x));
                }
                break;
            case MotionEvent.ACTION_UP:
                boolean accept = !consumed && tracking == event.getPointerId(0);
                cancelComparison();
                if (accept) {
                    int next = Math.round(index(event.getX()));
                    if (next != selected) choose.accept(next == 0 ? null : STYLES.get(next - 1).id);
                    performClick();
                }
                tracking = -1;
                settle();
                getParent().requestDisallowInterceptTouchEvent(false);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                cancelComparison();
                tracking = -1;
                settle();
                getParent().requestDisallowInterceptTouchEvent(false);
                break;
        }
        invalidate();
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        tracking = -1;
        previewDrag = false;
        stopSnap();
        cancelComparison();
        super.onDetachedFromWindow();
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) return step(1);
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) return step(-1);
        return super.onKeyDown(code, event);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setScrollable(true);
        if (selected > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        if (selected < lastPage()) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return step(1);
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return step(-1);
        return super.performAccessibilityAction(action, arguments);
    }
}
