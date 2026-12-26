package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.IOException;
import java.util.function.IntConsumer;
import org.phoenixpersonal.gr.color.ColorParams;

final class PalettePad extends View {
    private static final int COLOR_LESS = 0x01f00001;
    private static final int COLOR_MORE = 0x01f00002;
    private static final int TONE_LESS = 0x01f00003;
    private static final int TONE_MORE = 0x01f00004;
    private static final int CENTER = 0x01f00005;

    private static final int INTERVALS = 10;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RadialGradient halo = new RadialGradient(0, 0, 1,
            new int[]{0x96ffffff, 0x55ffede2, 0x00ffede2}, new float[]{0, .38f, 1}, Shader.TileMode.CLAMP);
    private final Matrix haloPosition = new Matrix();
    private final RectF surface = new RectF();
    private final PaletteGlass material;
    private final PaletteGesture gesture;
    private final PaletteGesture.Sink sink;
    private final PaletteHaptics haptics;
    private final PaletteMotion.Update pressUpdated;
    private final float density;
    private Bitmap field;
    private Bitmap reference;
    private int fieldAlpha = 255;
    private int rimOpacity = 255;
    private int opticalDepth;
    private PaletteLensOptics.FieldLens lens;
    private boolean lensUnavailable;
    private boolean watchingOptics, hot, late;
    private final IntConsumer thermal = state -> {
        hot = state >= PowerManager.THERMAL_STATUS_MODERATE;
        invalidate();
    };
    private final LocalGlassDeadline deadline = new LocalGlassDeadline(limited -> {
        late = limited;
        invalidate();
    });
    private final LocalGlassTrace opticalTrace = new LocalGlassTrace("palette-field");
    private PaletteMotion pressMotion;
    private float left, top, width, height;
    private float edge, expansion;
    private int pointer = -1;
    private boolean ownsGesture;
    private boolean moving;

    PalettePad(Context context, PaletteGesture.Sink sink, PaletteHaptics haptics, PaletteMotion.Update pressUpdated) {
        super(context);
        this.sink = sink;
        this.haptics = haptics;
        this.pressUpdated = pressUpdated;
        material = PaletteGlass.cameraSurface(context);
        density = getResources().getDisplayMetrics().density;
        ViewConfiguration configuration = ViewConfiguration.get(context);
        gesture = new PaletteGesture(sink, dp(18), configuration.getScaledTouchSlop(),
                ViewConfiguration.getDoubleTapTimeout());
        setFocusable(true);
        setClickable(true);
        setContentDescription("二维调色盘，横向颜色，纵向色调");
    }

    private int dp(int value) { return PaletteAppearance.dp(getContext(), value); }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        edge = Math.min(w, h);
        float reach = edge * .69f;
        left = (w - reach) * .5f;
        top = (h - reach) * .5f;
        width = height = reach;
        gesture.cancel();
        gesture.bounds(left, top, width, height);
    }

    void style(String id, int strength) {
        Bitmap next = PaletteStyleArt.fieldForId(id);
        Bitmap input = PaletteStyleArt.referenceForId(id);
        int alpha = (strength * 255 + 50) / 100;
        if (field != next || reference != input || fieldAlpha != alpha) {
            field = next;
            reference = input;
            fieldAlpha = alpha;
            syncOptics();
            invalidate();
        }
    }

    void setMaterial(int opacity, int depth) {
        if (rimOpacity == opacity && opticalDepth == depth) return;
        rimOpacity = opacity;
        opticalDepth = depth;
        syncOptics();
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        pressMotion = new PaletteMotion(this, false, (amount, settled) -> {
            expansion = amount;
            invalidate();
            pressUpdated.onMotion(amount, settled);
        });
        syncOptics();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible) syncOptics();
        else stopOptics();
    }

    private void syncOptics() {
        boolean active = opticalDepth > 0 && field != null && reference != null && isAttachedToWindow()
                && isShown() && getWindowVisibility() == VISIBLE && isHardwareAccelerated()
                && Build.VERSION.SDK_INT >= 33 && !lensUnavailable;
        if (!active) stopOptics();
        else if (!watchingOptics) {
            watchingOptics = true;
            hot = LocalGlassThermal.watch(this, thermal) >= PowerManager.THERMAL_STATUS_MODERATE;
            deadline.start(this);
        }
    }

    private void stopOptics() {
        if (watchingOptics) {
            LocalGlassThermal.unwatch(thermal);
            deadline.stop();
        }
        watchingOptics = hot = late = false;
        lens = null;
    }

    private boolean drawOptics(Canvas canvas, float x, float y) {
        boolean hardware = canvas.isHardwareAccelerated();
        int mode = rimOpacity == 0 ? 0 : rimOpacity == 255 ? 2 : 1;
        if (watchingOptics && !hot && !late && hardware) {
            try {
                if (lens == null) lens = new PaletteLensOptics.FieldLens(getContext());
                lens.draw(canvas, surface, field, reference, fieldAlpha, x, y, expansion, opticalDepth);
                opticalTrace.record(this, "local-field-submitted", mode, opticalDepth, true, false, true);
                return true;
            } catch (IOException | IllegalArgumentException | LinkageError error) {
                lensUnavailable = true;
                stopOptics();
                Log.w("PhoenixPaletteOptics", "Palette field glass unavailable", error);
            }
        }
        String state = opticalDepth == 0 ? "flat" : hot ? "thermal" : late ? "deadline"
                : lensUnavailable ? "shader-unavailable" : !hardware ? "canvas-software" : "source-unavailable";
        opticalTrace.record(this, state, mode, opticalDepth, watchingOptics, late, hardware);
        return false;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float half = edge * (.40f + .099f * expansion);
        float cx = getWidth() * .5f;
        float cy = getHeight() * .5f;
        surface.set(cx - half, cy - half, cx + half, cy + half);
        int snapshot = canvas.save();
        material.clip(canvas, surface);
        ColorParams params = sink.current();
        float x = left + width * params.padX(), y = top + height * params.padY();
        boolean drawn = drawOptics(canvas, x, y);
        if (!drawn) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xff303236);
            if (field == null || reference == null && fieldAlpha < 255) canvas.drawRect(surface, paint);
            if (field != null) {
                paint.setColor(0xffffffff);
                if (fieldAlpha < 255 && reference != null) canvas.drawBitmap(reference, null, surface, paint);
                if (fieldAlpha > 0) {
                    paint.setAlpha(fieldAlpha);
                    canvas.drawBitmap(field, null, surface, paint);
                }
            }
        }
        canvas.restoreToCount(snapshot);
        material.drawRim(canvas, surface, drawn ? 110 : rimOpacity);
        float spread = width * .23f;
        float proximity = spread > 0 ? 1 / (spread * spread) : 0;
        for (int i = 0; i <= INTERVALS; i++) {
            for (int j = 0; j <= INTERVALS; j++) {
                float gridX = left + i * width / INTERVALS;
                float gridY = top + j * height / INTERVALS;
                float dx = gridX - x, dy = gridY - y;
                float local = Math.max(0, 1 - (dx * dx + dy * dy) * proximity) * expansion;
                boolean axis = i == INTERVALS / 2 || j == INTERVALS / 2;
                int base = (axis ? 150 : 119) - j * 7;
                int alpha = Math.round(base + (238 - base) * local);
                paint.setColor((alpha << 24) | 0xfff7ed);
                canvas.drawCircle(gridX + dx * local * .14f, gridY + dy * local * .14f, density * ((axis ? 1.3f : 1.03f) + local * 1.55f), paint);
            }
        }
        float pointerRadius = density * (5.2f + 5.4f * expansion);
        if (expansion > 0) {
            float glow = pointerRadius * 2.05f;
            haloPosition.setScale(glow, glow);
            haloPosition.postTranslate(x, y);
            halo.setLocalMatrix(haloPosition);
            paint.setShader(halo);
            paint.setAlpha(Math.round(245 * expansion));
            canvas.drawCircle(x, y, glow, paint);
            paint.setShader(null);
        }
        paint.setColor(0xfffefcf9);
        canvas.drawCircle(x, y, pointerRadius, paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (!isEnabled() || width <= 0 || height <= 0) return false;
            ownsGesture = true;
            pointer = event.getPointerId(0);
            getParent().requestDisallowInterceptTouchEvent(true);
            setMoving(true);
            gesture.down(event.getX(), event.getY(), event.getEventTime());
            ColorParams state = sink.current();
            haptics.press(this, state.padX(), state.padY());
            return true;
        }
        if (!ownsGesture) return false;
        int index = pointer < 0 ? -1 : event.findPointerIndex(pointer);
        if (action == MotionEvent.ACTION_CANCEL) {
            gesture.cancel();
            endPointer();
        } else if (action == MotionEvent.ACTION_UP) {
            if (index >= 0) {
                gesture.up(event.getX(index), event.getY(index), event.getEventTime());
                feedbackAtCurrentPoint();
                performClick();
            }
            endPointer();
        } else if (index < 0 || (action == MotionEvent.ACTION_POINTER_UP && event.getActionIndex() == index)) {
            // Keep ownership of the stream to UP/CANCEL. Don't substitute another finger's position.
            pointer = -1;
            gesture.cancel();
            setMoving(false);
        } else if (action == MotionEvent.ACTION_MOVE) {
            gesture.move(event.getX(index), event.getY(index));
            feedbackAtCurrentPoint();
        }
        return true;
    }

    private void endPointer() {
        if (ownsGesture && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        ownsGesture = false;
        pointer = -1;
        setMoving(false);
    }

    private void setMoving(boolean active) {
        if (moving == active) return;
        moving = active;
        if (pressMotion != null) pressMotion.setOpen(active);
    }

    private void feedbackAtCurrentPoint() {
        ColorParams state = sink.current();
        haptics.move(this, state.padX(), state.padY());
    }

    @Override protected void onDetachedFromWindow() {
        gesture.cancel();
        endPointer();
        if (pressMotion != null) pressMotion.dispose();
        pressMotion = null;
        stopOptics();
        expansion = 0;
        super.onDetachedFromWindow();
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
        ColorParams params = sink.current();
        info.setText("色彩 " + Math.round(params.get(ColorParams.SATURATION) * 100)
                + "，影调 " + Math.round(params.get(ColorParams.TONALITY) * 100));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(COLOR_LESS, "降低色彩浓度"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(COLOR_MORE, "提高色彩浓度"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(TONE_LESS, "柔和影调"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(TONE_MORE, "加深影调"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(CENTER, "调色点回中"));
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        return adjust(action, false) || super.performAccessibilityAction(action, arguments);
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        int action;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT: action = COLOR_LESS; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: action = COLOR_MORE; break;
            case KeyEvent.KEYCODE_DPAD_UP: action = TONE_MORE; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: action = TONE_LESS; break;
            case KeyEvent.KEYCODE_DPAD_CENTER: return adjust(CENTER, false);
            default: return super.onKeyDown(keyCode, event);
        }
        return adjust(action, true) || super.onKeyDown(keyCode, event);
    }

    private boolean adjust(int action, boolean yieldAtLimit) {
        if (!isEnabled()) return false;
        ColorParams params = sink.current();
        ColorParams next;
        switch (action) {
            case COLOR_LESS: next = params.with(ColorParams.SATURATION, params.get(ColorParams.SATURATION) - .05f); break;
            case COLOR_MORE: next = params.with(ColorParams.SATURATION, params.get(ColorParams.SATURATION) + .05f); break;
            case TONE_LESS: next = params.with(ColorParams.TONALITY, params.get(ColorParams.TONALITY) - .05f); break;
            case TONE_MORE: next = params.with(ColorParams.TONALITY, params.get(ColorParams.TONALITY) + .05f); break;
            case CENTER: next = params.resetPad(); break;
            default: return false;
        }
        if (yieldAtLimit && next.equals(params)) return false;
        sink.submit(next);
        return true;
    }
}
