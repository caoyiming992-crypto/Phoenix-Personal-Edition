package org.phoenixpersonal.gr.palette;

import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** Draw-time material for the frozen zoom wheel. The OEM still computes every graduation and label. */
public final class NativeWheelPaint {
    public static final int MINOR = 0, MAJOR = 1, POINTER = 2, LABEL = 3;
    private static final ColorFilter[] INK = {
        tint(0xffbfcbd3), tint(0xfff2f4f5), tint(0xffffd499), tint(0xfff8fafb)
    };
    private static final int[] BAND = {0x15131a22,0x35121a22,0xab111820,0xd9111820};
    private final Paint[] original;
    private final ColorFilter[] filters;
    private final float[][] shadows;
    private final int[] shadowColor;
    private Paint mask;
    private Shader oldShader, band;
    private int oldColor, width, height, disc;
    private boolean side;

    public NativeWheelPaint(int count) {
        original = new Paint[count];
        filters = new ColorFilter[count];
        shadows = new float[count][3];
        shadowColor = new int[count];
    }

    private static ColorFilter tint(int color) {
        return new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN);
    }

    public void ink(int i, Paint paint, int role, float density) {
        if (paint == null) return;
        original[i] = paint;
        filters[i] = paint.getColorFilter();
        shadows[i][0] = paint.getShadowLayerRadius();
        shadows[i][1] = paint.getShadowLayerDx();
        shadows[i][2] = paint.getShadowLayerDy();
        shadowColor[i] = paint.getShadowLayerColor();
        paint.setColorFilter(INK[role]);
        paint.setShadowLayer((role==LABEL ? 1.6f : .8f)*density,0,.5f*density,0xe0101317);
    }

    public void mask(View view, Paint paint, boolean vertical, int discHeight) {
        int w = view.getWidth(), h = view.getHeight();
        if (w <= 0 || h <= 0 || paint == null || paint.getAlpha() == 0) return;
        if (band == null || w != width || h != height || side != vertical || disc != discHeight) {
            width=w; height=h; side=vertical; disc=discHeight;
            float halfSpan = (vertical ? h : w) * .5f;
            float rise = vertical ? w : Math.min(h, Math.max(1,discHeight));
            float radius = (halfSpan*halfSpan+rise*rise)/(2*rise);
            float density = view.getResources().getDisplayMetrics().density;
            float extent = Math.min(.95f, 54*density/radius);
            band = new RadialGradient(vertical ? w-radius : w*.5f, vertical ? h*.5f : radius, radius,
                    BAND, new float[]{0,1-extent,1-extent*.40f,1}, Shader.TileMode.CLAMP);
        }
        mask = paint;
        oldColor = paint.getColor();
        oldShader = paint.getShader();
        paint.setColor(0xffffffff);
        paint.setShader(band);
    }

    public void restore() {
        if (mask != null) {
            mask.setShader(oldShader);
            mask.setColor(oldColor);
            mask = null;
            oldShader = null;
        }
        for (int i=original.length-1;i>=0;i--) {
            Paint paint = original[i];
            if (paint == null) continue;
            paint.setColorFilter(filters[i]);
            if (shadows[i][0] > 0)
                paint.setShadowLayer(shadows[i][0],shadows[i][1],shadows[i][2],shadowColor[i]);
            else paint.clearShadowLayer();
            original[i] = null;
            filters[i] = null;
        }
    }
}
