package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.function.DoubleUnaryOperator;
import org.phoenixpersonal.gr.color.ColorParams;
import org.phoenixpersonal.gr.color.LutCompiler;

final class PaletteCurve extends View {
    private static final String[] NODES = {"低点", "中点", "高点"};
    private static final String[] CHANNELS = {"亮度曲线", "红色曲线", "绿色曲线", "蓝色曲线"};
    private static final int ACTION_BASE = 0x01f00021;
    private static final int[] STROKES = {PaletteAppearance.ACCENT, 0xffef9c90, 0xff95c9a7, 0xff97b6f3};
    private static final float OFFSET = .24f;

    private final PaletteDock dock;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final int paddingX;
    private final int paddingY;
    private ColorParams params;
    private DoubleUnaryOperator output;
    private int channel = -1;
    private int selected = ColorParams.CURVE_MID;
    private int pointer = -1;
    private boolean ownsGesture;

    PaletteCurve(Context context, PaletteDock dock) {
        super(context);
        this.dock = dock;
        paddingX = PaletteAppearance.dp(context, 16);
        paddingY = PaletteAppearance.dp(context, 8);
        setFocusable(true);
        setClickable(true);
    }

    void sync(int nextChannel, ColorParams next) {
        if (channel == nextChannel && next.equals(params)) return;
        channel = nextChannel;
        params = next;
        output = LutCompiler.curve(params, channel);
        setContentDescription(CHANNELS[channel]);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth() - 2f * paddingX;
        float h = getHeight() - 2f * paddingY;
        if (w <= 0 || h <= 0 || output == null) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(PaletteAppearance.SURFACE);
        float radius = PaletteAppearance.dp(getContext(), 8);
        canvas.drawRoundRect(paddingX, paddingY, paddingX + w, paddingY + h, radius, radius, paint);
        paint.setStrokeWidth(Math.max(1, PaletteAppearance.dp(getContext(), 1)));
        paint.setColor(0x505e7171);
        for (int i = 1; i < 4; i++) {
            float x = paddingX + w * i / 4;
            float y = paddingY + h * i / 4;
            canvas.drawLine(x, paddingY, x, paddingY + h, paint);
            canvas.drawLine(paddingX, y, paddingX + w, y, paint);
        }
        paint.setColor(0x806d827f);
        canvas.drawLine(paddingX, paddingY + h, paddingX + w, paddingY, paint);

        path.rewind();
        path.moveTo(paddingX, paddingY + h);
        for (int i = 1; i <= 48; i++) {
            double x = i / 48d;
            path.lineTo(paddingX + w * (float) x,
                    paddingY + h * (1 - (float) output.applyAsDouble(x)));
        }
        paint.setColor(STROKES[channel]);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(PaletteAppearance.dp(getContext(), 2));
        canvas.drawPath(path, paint);
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < NODES.length; i++) {
            float x = nodeBase(i);
            float y = x + OFFSET * params.get(ColorParams.curve(channel, i));
            paint.setColor(i == selected ? PaletteAppearance.PAPER : STROKES[channel]);
            canvas.drawCircle(paddingX + w * x, paddingY + h * (1 - y),
                    PaletteAppearance.dp(getContext(), i == selected ? 5 : 3), paint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!isEnabled() || getWidth() <= 2 * paddingX || getHeight() <= 2 * paddingY) return false;
                ownsGesture = true;
                pointer = event.getPointerId(0);
                float x = (event.getX() - paddingX) / (getWidth() - 2 * paddingX);
                selected = Math.max(0, Math.min(NODES.length - 1, Math.round(x * 4) - 1));
                getParent().requestDisallowInterceptTouchEvent(true);
                applyY(event.getY());
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                int index = pointer < 0 ? -1 : event.findPointerIndex(pointer);
                if (index >= 0) applyY(event.getY(index)); else pointer = -1;
                return ownsGesture;
            case MotionEvent.ACTION_UP:
                if (!ownsGesture) return false;
                if (pointer >= 0) {
                    applyY(event.getY());
                    performClick();
                }
                release();
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (event.getPointerId(event.getActionIndex()) == pointer) pointer = -1;
                return ownsGesture;
            case MotionEvent.ACTION_CANCEL:
                release();
                return true;
            default:
                return ownsGesture;
        }
    }

    @Override protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
        if (params == null || channel < 0) return;
        StringBuilder positions = new StringBuilder();
        for (int i = 0; i < NODES.length; i++) {
            positions.append(NODES[i]).append(' ').append(PaletteDock.signed(params.get(ColorParams.curve(channel, i)))).append(' ');
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(ACTION_BASE + 2 * i, "降低" + NODES[i]));
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(ACTION_BASE + 2 * i + 1, "提高" + NODES[i]));
        }
        info.setText(positions);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        int move = action - ACTION_BASE;
        if (isEnabled() && move >= 0 && move < 2 * NODES.length) {
            selected = move / 2;
            bump(move % 2 == 0 ? -.05f : .05f);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (!isEnabled()) return super.onKeyDown(keyCode, event);
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (selected == 0) break;
                selected--;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (selected == NODES.length - 1) break;
                selected++;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (bump(.05f)) return true;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (bump(-.05f)) return true;
                break;
            default: break;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void applyY(float y) {
        float position = 1 - (y - paddingY) / (getHeight() - 2 * paddingY);
        dock.submit(dock.current().with(ColorParams.curve(channel, selected), (position - nodeBase(selected)) / OFFSET));
    }

    private boolean bump(float step) {
        ColorParams current = dock.current();
        int key = ColorParams.curve(channel, selected);
        ColorParams next = current.with(key, current.get(key) + step);
        dock.submit(next);
        invalidate();
        return !next.equals(current);
    }

    private void release() {
        if (ownsGesture && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        ownsGesture = false;
        pointer = -1;
    }

    private static float nodeBase(int node) { return (node + 1) * .25f; }
}
