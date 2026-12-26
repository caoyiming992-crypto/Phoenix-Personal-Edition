package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.SeekBar;
import org.phoenixpersonal.gr.color.ColorParams;

/** Compact controls whose numbers update without resizing the camera dock. */
final class PaletteStyleControls {
    private PaletteStyleControls() {}

    static final class Readout extends View {
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float labelSize, numberSize, density;
        private final String[] labels = {"色调", "颜色", "强度"};
        private final int[] values = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        private final String[] formatted = {"0", "0", "0%"};

        Readout(Context context) {
            super(context);
            text.setTextAlign(Paint.Align.CENTER);
            density = getResources().getDisplayMetrics().density;
            labelSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10, getResources().getDisplayMetrics());
            numberSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13, getResources().getDisplayMetrics());
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void update(ColorParams params, int strength) {
            int tone = Math.round(params.get(ColorParams.TONALITY) * 100);
            int color = Math.round(params.get(ColorParams.SATURATION) * 100);
            if (tone == values[0] && color == values[1] && strength == values[2]) return;
            values[0] = tone;
            values[1] = color;
            values[2] = strength;
            formatted[0] = signed(tone);
            formatted[1] = signed(color);
            formatted[2] = strength + "%";
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float columnWidth = Math.min(getWidth() / 3f, 65 * density);
            text.setTypeface(Typeface.MONOSPACE);
            text.setTextSize(numberSize);
            float valueWidth = Math.max(text.measureText(formatted[0]), Math.max(text.measureText(formatted[1]), text.measureText(formatted[2])));
            text.setTypeface(Typeface.DEFAULT);
            text.setTextSize(labelSize);
            float labelWidth = text.measureText(labels[0]);
            boolean singleLine = columnWidth >= labelWidth + valueWidth + 6 * density;
            for (int i = 0; i < labels.length; i++) {
                float x = getWidth() * .5f + (i - 1) * columnWidth;
                text.setColor(PaletteAppearance.MUTED);
                text.setTypeface(Typeface.DEFAULT);
                text.setTextSize(labelSize);
                float line = (getHeight() - text.ascent() - text.descent()) * .5f;
                canvas.drawText(labels[i], x - (singleLine ? (valueWidth + 3 * density) / 2 : 0),
                        singleLine ? line : getHeight() * .40f, text);
                text.setColor(PaletteAppearance.PAPER);
                text.setTypeface(Typeface.MONOSPACE);
                text.setTextSize(numberSize);
                canvas.drawText(formatted[i], x + (singleLine ? (labelWidth + 3 * density) / 2 : 0),
                        singleLine ? line : getHeight() * .76f, text);
            }
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setText("色调 " + formatted[0] + "，颜色 " + formatted[1] + "，强度 " + formatted[2]);
        }

        private static String signed(int value) { return value > 0 ? "+" + value : Integer.toString(value); }
    }

    /** SeekBar owns accessibility, keyboard, tap and drag input. Only its drawing is replaced. */
    static final class Strength extends SeekBar {
        private static final int MARKS = 10;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private int last = -1;
        private String value = "0%";
        private boolean trackGlass, attempted, thermalFallback;
        private int refraction = 100;
        private PaletteLensOptics.TickLens tickLens;
        private final LocalGlassTrace trace = new LocalGlassTrace("strength");
        private boolean monitoring;
        private final java.util.function.IntConsumer thermal = this::onThermalStatus;

        Strength(Context context) {
            super(context);
            density = getResources().getDisplayMetrics().density;
            trackGlass = PaletteGlass.standardEnabled(context);
            setMax(100);
            setKeyProgressIncrement(5);
            setContentDescription("风格强度");
            int padding = Math.round(26 * density);
            setPadding(padding, 0, padding, 0);
            setBackground(null);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setTrackGlass(boolean enabled) {
            if (trackGlass == enabled) return;
            trackGlass = enabled;
            if (!enabled) {
                stopThermalListener();
                tickLens = null;
            }
            attempted = false;
            prepareLens();
            invalidate();
        }

        void setTrackRefraction(int percent) {
            refraction = Math.max(0, Math.min(100, percent));
            invalidate();
        }

        private void prepareLens() {
            if (!trackGlass || attempted || !isAttachedToWindow() || !isHardwareAccelerated()
                    || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
            if (!monitoring) {
                monitoring = true;
                thermalFallback = LocalGlassThermal.watch(this, thermal) >= PowerManager.THERMAL_STATUS_MODERATE;
            }
            if (thermalFallback) return;
            attempted = true;
            try {
                tickLens = new PaletteLensOptics.TickLens(getContext());
            } catch (java.io.IOException | IllegalArgumentException | LinkageError error) {
                Log.w("PhoenixPaletteOptics", "Strength tick lens unavailable", error);
            }
        }

        private void onThermalStatus(int status) {
            boolean fallback = status >= PowerManager.THERMAL_STATUS_MODERATE;
            if (!monitoring || thermalFallback == fallback) return;
            thermalFallback = fallback;
            last = -1;
            attempted = false;
            if (fallback) tickLens = null;
            else prepareLens();
            invalidate();
        }

        private void stopThermalListener() {
            if (monitoring) LocalGlassThermal.unwatch(thermal);
            monitoring = false;
            thermalFallback = false;
            last = -1;
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            prepareLens();
        }

        @Override protected void onDetachedFromWindow() {
            stopThermalListener();
            tickLens = null;
            attempted = false;
            trace.record(this, "detached", trackGlass ? 2 : 0, refraction, false, false, isHardwareAccelerated());
            super.onDetachedFromWindow();
        }

        @Override protected synchronized void onDraw(Canvas canvas) {
            if (!attempted && trackGlass && canvas.isHardwareAccelerated()) prepareLens();
            int progress = getProgress();
            if (last != progress) {
                last = progress;
                value = progress + (thermalFallback ? "% · 温控简化" : "%");
            }
            float left = getPaddingLeft();
            float right = getWidth() - getPaddingRight();
            float tickY = getHeight() * .43f;
            boolean hardware = canvas.isHardwareAccelerated();
            String state;
            if (tickLens != null && hardware) {
                tickLens.draw(canvas, left, right, tickY, density, progress, refraction);
                state = "local-ticks-submitted";
            } else {
                drawMarks(canvas, left, right, tickY, progress);
                state = !trackGlass ? "plain" : thermalFallback ? "thermal" : !hardware ? "canvas-software"
                        : Build.VERSION.SDK_INT < 33 ? "api-unavailable" : "shader-unavailable";
            }
            trace.record(this, state, trackGlass ? 2 : 0, refraction, monitoring, false, hardware);
            float cursor = left + (right - left) * progress / 100f;
            paint.setColor(0xe0111111);
            paint.setStrokeWidth(density * 4.2f);
            canvas.drawLine(cursor, tickY - 5.4f * density, cursor, tickY + 5.4f * density, paint);
            paint.setColor(PaletteAppearance.PAPER);
            paint.setStrokeWidth(density * 2.4f);
            canvas.drawLine(cursor, tickY - 5.4f * density, cursor, tickY + 5.4f * density, paint);
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextSize(density * 12);
            drawLabel(canvas, "−", left - 11 * density, tickY + density * 4);
            drawLabel(canvas, "+", right + 11 * density, tickY + density * 4);
            paint.setTextSize(density * 10);
            drawLabel(canvas, value, getWidth() * .5f, getHeight() - density * 6);
        }

        private void drawLabel(Canvas canvas, String text, float x, float y) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(density * 2);
            paint.setColor(0xd1111111);
            canvas.drawText(text, x, y, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(PaletteAppearance.PAPER);
            canvas.drawText(text, x, y, paint);
        }

        private void drawMarks(Canvas canvas, float left, float right, float tickY, int progress) {
            for (int i = 0; i <= MARKS; i++) {
                float x = left + (right - left) * i / MARKS;
                float markPercent = i * 100f / MARKS;
                boolean active = markPercent <= progress && (progress > 0 || i == 0);
                float half = density * (i % 5 == 0 ? 4.4f : 3.8f);
                float width = density * (i == MARKS / 2 ? 1.75f : 1.45f);
                paint.setColor(0xd1111111);
                paint.setStrokeWidth(width + 1.9f * density);
                canvas.drawLine(x, tickY - half, x, tickY + half, paint);
                paint.setColor(active ? 0xfff7f0e1 : 0xffbab6af);
                paint.setStrokeWidth(width);
                canvas.drawLine(x, tickY - half, x, tickY + half, paint);
            }
        }
    }
}
