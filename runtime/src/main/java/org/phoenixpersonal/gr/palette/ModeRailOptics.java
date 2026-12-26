package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import java.io.IOException;
import java.util.Arrays;

/** Visible native label centers register the local backing sampled by the moving lens. */
@android.annotation.TargetApi(33)
final class ModeRailOptics {
    private final RuntimeShader backing, lens;
    private final Paint backingPaint = new Paint(), lensPaint = new Paint();
    private final Rect rail = new Rect(), selection = new Rect();
    private final float[] last = new float[8];
    private int depth = -1;
    private final float density;

    ModeRailOptics(Context context) throws IOException {
        density = context.getResources().getDisplayMetrics().density;
        backing = new RuntimeShader(PaletteLensOptics.readAsset(context, "phoenix/palette/r2/optics/mode-rail.agsl"));
        lens = PaletteLensOptics.compileLens(PaletteLensOptics.readSource(context));
        backing.setFloatUniform("d", density);
        lens.setFloatUniform("uDensity", density);
        backingPaint.setShader(backing);
        lensPaint.setShader(lens);
        Arrays.fill(last, Float.NaN);
    }

    void draw(Canvas canvas, Rect range, Rect selected, float[] edges, int percent, int alpha) {
        boolean geometry = !rail.equals(range);
        if (geometry) {
            rail.set(range);
            backing.setFloatUniform("box", (float)rail.left,rail.top,rail.width(),rail.height());
            lens.setFloatUniform("uRailSize", (float)Math.max(1,rail.right),Math.max(1,rail.bottom),
                    Math.max(1,rail.right),Math.max(1,rail.bottom));
        }
        boolean changed = !Arrays.equals(last, edges);
        if (changed) {
            System.arraycopy(edges,0,last,0,edges.length);
            backing.setFloatUniform("edgesA",edges[0],edges[1],edges[2],edges[3]);
            backing.setFloatUniform("edgesB",edges[4],edges[5],edges[6],edges[7]);
        }
        if (changed || geometry) lens.setInputShader("uRail",backing);
        backingPaint.setAlpha(alpha);
        canvas.drawRect(range,backingPaint);
        if (selected.isEmpty()) return;
        if (!selection.equals(selected)) {
            selection.set(selected);
            lens.setFloatUniform("uLens", (float)selected.left,selected.top,selected.width(),selected.height());
        }
        if (depth != percent) {
            depth = percent;
            lens.setFloatUniform("uDepth", 6f*density*percent/100);
        }
        lensPaint.setAlpha(alpha);
        canvas.drawRect(selected,lensPaint);
    }
}
