package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.SeekBar;
import android.widget.TextView;

final class PaletteAppearance {
    static final int INK = 0xff181717;
    static final int ACCENT = 0xffbfe1d1;
    static final int PAPER = 0xfff4faf6;
    static final int MUTED = 0xffcfdbd3;
    static final int SURFACE = 0xaf202b25;
    static final int PANEL = 0xff202a24;
    static final int LINE = 0xff465a4e;

    private PaletteAppearance() {}

    static int dp(Context context, int size) {
        return Math.round(context.getResources().getDisplayMetrics().density * size);
    }

    static GradientDrawable rounded(Context context, int fill, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(context, radius));
        return background;
    }

    static RippleDrawable touch(Context context, int fill, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x38ffffff), rounded(context, fill, radius),
                rounded(context, PAPER, radius));
    }

    /** Keep thumbnail pixels and captions inside their rounded frame on either Canvas backend. */
    static FrameLayout thumbnailFrame(Context context, int fill, int radiusDp) {
        int radius = dp(context, radiusDp);
        FrameLayout frame = new FrameLayout(context) {
            private final Path mask = new Path();
            @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
                super.onSizeChanged(w, h, oldw, oldh);
                mask.rewind();
                mask.addRoundRect(0, 0, w, h, radius, radius, Path.Direction.CW);
            }
            @Override protected void dispatchDraw(Canvas canvas) {
                int save = canvas.save();
                canvas.clipPath(mask);
                super.dispatchDraw(canvas);
                canvas.restoreToCount(save);
            }
        };
        frame.setBackground(rounded(context, fill, radiusDp));
        return frame;
    }

    static TextView label(Context context, int size) {
        TextView label = new TextView(context);
        label.setGravity(Gravity.CENTER);
        label.setTextColor(MUTED);
        label.setTextSize(size);
        label.setIncludeFontPadding(false);
        label.setSingleLine(true);
        return label;
    }

    static SeekBar slider(Context context) {
        SeekBar slider = new SeekBar(context);
        styleSlider(slider);
        return slider;
    }

    static void styleSlider(SeekBar slider) {
        slider.setProgressTintList(ColorStateList.valueOf(ACCENT));
        slider.setThumbTintList(ColorStateList.valueOf(PAPER));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(0xff615d5a));
    }

    enum Mark { PALETTE, SETTINGS, RESET, ADVANCED, BACK, FOLD }

    private static Path settingsOutline() {
        Path line = new Path();
        for (int i = 0; i < 32; i++) {
            double angle = (i - .5) * Math.PI / 16;
            float r = (i & 3) < 2 ? 10f : 7.7f;
            float x = (float)Math.cos(angle) * r, y = (float)Math.sin(angle) * r;
            if (i == 0) line.moveTo(x, y); else line.lineTo(x, y);
        }
        line.close();
        return line;
    }
    private static final Path SETTINGS_OUTLINE = settingsOutline();

    /** Original glyphs drawn with the same stroke treatment as the dock. */
    static View icon(Context context, Mark mark, String description) {
        View icon = new View(context) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path line = new Path();

            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                float scale = getResources().getDisplayMetrics().density;
                canvas.save();
                canvas.translate(getWidth() * .5f, getHeight() * .5f);
                canvas.scale(scale, scale);
                paint.setColor(isSelected() ? ACCENT : PAPER);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.8f);
                paint.setStrokeCap(Paint.Cap.ROUND);
                line.reset();
                switch (mark) {
                    case PALETTE:
                        canvas.drawRoundRect(-10, -10, 10, 10, 4, 4, paint);
                        paint.setStyle(Paint.Style.FILL);
                        for (int i = -1; i <= 1; i++) {
                            for (int j = -1; j <= 1; j++) {
                                canvas.drawCircle(i * 5, j * 5, i == 0 && j == 0 ? 2.1f : .85f, paint);
                            }
                        }
                        break;
                    case SETTINGS:
                        paint.setStrokeJoin(Paint.Join.ROUND);
                        canvas.drawCircle(0, 0, 3.1f, paint);
                        canvas.drawPath(SETTINGS_OUTLINE, paint);
                        break;
                    case RESET:
                        canvas.drawArc(-7, -6, 8, 9, -138, 293, false, paint);
                        line.moveTo(-7, -8);
                        line.lineTo(-7, -2);
                        line.lineTo(-1, -2);
                        canvas.drawPath(line, paint);
                        break;
                    case ADVANCED:
                        paint.setStyle(Paint.Style.FILL);
                        for (int i = -1; i <= 1; i++) canvas.drawCircle(i * 5, 0, 1.4f, paint);
                        break;
                    case BACK:
                        line.moveTo(3, -6);
                        line.lineTo(-3, 0);
                        line.lineTo(3, 6);
                        canvas.drawPath(line, paint);
                        break;
                    case FOLD:
                        line.moveTo(-6, -3);
                        line.lineTo(0, 3);
                        line.lineTo(6, -3);
                        canvas.drawPath(line, paint);
                        break;
                }
                canvas.restore();
            }
        };
        icon.setBackground(touch(context, mark == Mark.BACK || mark == Mark.RESET ? 0 : SURFACE, 24));
        icon.setContentDescription(description);
        icon.setFocusable(true);
        return icon;
    }
}
