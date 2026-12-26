package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** A local painted surface with no dependency on preview pixels or the capture path. */
public final class PaletteGlass extends Drawable {
    private static final String PREFERENCES = "phoenix_personal_palette";
    private static final String STANDARD_GLASS = "standard_glass";
    private final float density;
    private final float corner;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path outline = new Path();
    private final RectF pathBounds = new RectF(Float.NaN, 0, 0, 0);
    private final Matrix gradientMatrix = new Matrix();
    private final int solid;
    private final LinearGradient finish;
    private final LinearGradient shade = gradient(PaletteGlassStyle.SHADE_TOP, PaletteGlassStyle.SHADE_BOTTOM);
    private final LinearGradient shine;
    private final PaletteGlassStyle.Contour contour = new PaletteGlassStyle.Contour() {
        @Override public void move(float x, float y) { outline.moveTo(x, y); }
        @Override public void line(float x, float y) { outline.lineTo(x, y); }
        @Override public void cubic(float x1, float y1, float x2, float y2, float x, float y) {
            outline.cubicTo(x1, y1, x2, y2, x, y);
        }
        @Override public void close() { outline.close(); }
    };
    private boolean enabled;
    private float emphasis;
    private int alpha = 255;

    public PaletteGlass(Context context) {
        this(context, false, PaletteGlassStyle.CORNER_DP);
    }

    static PaletteGlass tabLens(Context context) {
        return new PaletteGlass(context, true, PaletteGlassStyle.CORNER_DP);
    }

    static PaletteGlass cameraSurface(Context context) {
        return new PaletteGlass(context, false, 24);
    }

    private PaletteGlass(Context context, boolean lens, float cornerDp) {
        density = context.getResources().getDisplayMetrics().density;
        corner = cornerDp * density;
        enabled = standardEnabled(context);
        solid = lens ? 0xff393736 : PaletteGlassStyle.SOLID;
        finish = new LinearGradient(0, 0, 0, 1, lens
                ? new int[] {0xf3484645, 0xf1393837, 0xf6272726}
                : new int[] {PaletteGlassStyle.TOP, 0xf5222c26, PaletteGlassStyle.BOTTOM},
                null, Shader.TileMode.CLAMP);
        // A narrow off-center reflection gives the rim direction without washing out its face.
        shine = new LinearGradient(0, 0, 1, 1, lens
                ? new int[] {0x20f7f6f5, 0x77fbf3ec, 0x14eeeeee, 0x38f3f1ef}
                : new int[] {0x22f7f6f5, PaletteGlassStyle.SHINE_TOP, 0x12eeeeee, PaletteGlassStyle.SHINE_BOTTOM},
                new float[] {0, .32f, .69f, 1}, Shader.TileMode.CLAMP);
    }

    public static boolean standardEnabled(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(STANDARD_GLASS, true);
    }

    public static void setStandardEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putBoolean(STANDARD_GLASS, enabled).apply();
    }

    public void setEnabled(boolean next) {
        if (enabled == next) return;
        enabled = next;
        invalidateSelf();
    }

    public void setEmphasis(float next) {
        next = Math.max(0, Math.min(1, next));
        if (emphasis == next) return;
        emphasis = next;
        invalidateSelf();
    }

    /** Use the drawable's region for a shared fill, rim and child clip. Save / restore on the caller's canvas. */
    public void clip(Canvas canvas, RectF bounds) {
        ensureOutline(bounds.left, bounds.top, bounds.right, bounds.bottom);
        canvas.clipPath(outline);
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        if (bounds.isEmpty() || alpha == 0) return;
        ensureOutline(bounds.left, bounds.top, bounds.right, bounds.bottom);
        paint.setStyle(Paint.Style.FILL);
        if (!enabled) {
            drawSolid(canvas, solid, alpha);
            return;
        }
        drawGradient(canvas, finish, alpha);
        if (emphasis > 0) drawSolid(canvas, PaletteGlassStyle.SELECTION,
                Math.round(Color.alpha(PaletteGlassStyle.SELECTION) * emphasis * alpha / 255));
        drawEdge(canvas, alpha);
    }

    /** A finish over an existing color field or preview. It never samples or dims the whole image. */
    void drawRim(Canvas canvas, RectF bounds, int opacity) {
        if (bounds.isEmpty() || opacity == 0) return;
        ensureOutline(bounds.left, bounds.top, bounds.right, bounds.bottom);
        drawEdge(canvas, opacity);
    }

    private void drawEdge(Canvas canvas, int opacity) {
        int saved = canvas.save();
        canvas.clipPath(outline);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(PaletteGlassStyle.SHADE_WIDTH_DP * density);
        drawGradient(canvas, shade, opacity);
        paint.setStrokeWidth(PaletteGlassStyle.SHINE_WIDTH_DP * density);
        drawGradient(canvas, shine, opacity);
        canvas.restoreToCount(saved);
    }

    private void ensureOutline(float l, float t, float r, float b) {
        if (pathBounds.left == l && pathBounds.top == t && pathBounds.right == r && pathBounds.bottom == b) return;
        pathBounds.set(l, t, r, b);
        outline.rewind();
        if (pathBounds.isEmpty()) return;
        PaletteGlassStyle.trace(contour, l, t, r, b, corner);
        gradientMatrix.setScale(1, pathBounds.height());
        gradientMatrix.postTranslate(0, t);
        finish.setLocalMatrix(gradientMatrix);
        shade.setLocalMatrix(gradientMatrix);
        gradientMatrix.setScale(pathBounds.width(), pathBounds.height());
        gradientMatrix.postTranslate(l, t);
        shine.setLocalMatrix(gradientMatrix);
    }

    private void drawGradient(Canvas canvas, Shader gradient, int opacity) {
        paint.setColor(Color.WHITE);
        paint.setAlpha(opacity);
        paint.setShader(gradient);
        canvas.drawPath(outline, paint);
    }

    private void drawSolid(Canvas canvas, int color, int opacity) {
        paint.setShader(null);
        paint.setColor(color);
        paint.setAlpha(opacity);
        canvas.drawPath(outline, paint);
    }

    private static LinearGradient gradient(int top, int bottom) {
        return new LinearGradient(0, 0, 0, 1, top, bottom, Shader.TileMode.CLAMP);
    }

    @Override public void setAlpha(int next) {
        if (alpha == next) return;
        alpha = next;
        invalidateSelf();
    }

    @Override public int getAlpha() { return alpha; }

    @Override public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
        invalidateSelf();
    }

    @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
