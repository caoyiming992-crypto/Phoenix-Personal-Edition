package org.phoenixpersonal.gr.palette;

import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Local rail texture shared by normal rail painting and the selected lens sampler. */
abstract class PaletteLensOptics {
    private static final String SOURCE = "phoenix/palette/r2/optics/prism-lens.agsl";
    private static final int MAX_TEXTURE_WIDTH = 512;
    private static final int MAX_TEXTURE_HEIGHT = 128;
    private static String cachedSource;

    private final Paint railPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint lensPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF track = new RectF();
    private final RectF lens = new RectF();
    private Bitmap rail;
    private float density;

    private PaletteLensOptics(Shader shader) { lensPaint.setShader(shader); }

    static PaletteLensOptics create(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null;
        try {
            return new Api33(readSource(context));
        } catch (IOException | IllegalArgumentException | LinkageError failure) {
            Log.w("PhoenixPaletteOptics", "Local rail shader unavailable. Using standard glass.", failure);
            return null;
        }
    }

    static synchronized String readSource(Context context) throws IOException {
        if (cachedSource != null) return cachedSource;
        cachedSource = readAsset(context, SOURCE);
        return cachedSource;
    }

    static String readAsset(Context context, String path) throws IOException {
        // In the Addon route the host AssetManager belongs to the camera package.
        InputStream resource = PaletteLensOptics.class.getClassLoader().getResourceAsStream("assets/" + path);
        try (InputStream input = resource != null ? resource : context.getAssets().open(path)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    static RuntimeShader compileLens(String source) {
        return compileLens(source, source.replace("uRail.eval(", "sample(uRail, "));
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private static RuntimeShader compileLens(String source, String legacy) {
        try {
            return new RuntimeShader(source);
        } catch (IllegalArgumentException error) {
            // Older Android Skia compilers spell child.eval(p) as sample(child, p).
            if (error.getMessage() == null || !error.getMessage().contains("cannot swizzle value of type 'shader'")) {
                throw error;
            }
            return new RuntimeShader(legacy);
        }
    }

    /** Both paints sample the same mark pattern. Only the thumb displaces its coordinates. */
    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    static final class TickLens {
        private final RuntimeShader marks, lens;
        private final Paint marksPaint = new Paint(), lensPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float left = Float.NaN, right, tickY, density;
        private int lastProgress = -1, lastRefraction = -1;

        TickLens(Context context) throws IOException {
            marks = new RuntimeShader(readAsset(context, "phoenix/palette/r2/optics/strength-ticks.agsl"));
            lens = compileLens(readSource(context));
            marksPaint.setShader(marks);
            lensPaint.setShader(lens);
        }

        void draw(Canvas canvas, float lo, float hi, float y, float d, int progress, int refraction) {
            float radius = 7.5f * d;
            float cursor = lo + (hi - lo) * (progress / 100f);
            boolean layout = left != lo || right != hi || tickY != y || density != d;
            if (layout) {
                left = lo;
                right = hi;
                tickY = y;
                density = d;
                marks.setFloatUniform("uGeometry", lo, hi, y, d);
                // The child shader uses view-local coordinates, including padding, for both paints.
                float width = Math.max(1, hi + radius + 1);
                float height = Math.max(1, y + radius + 1);
                lens.setFloatUniform("uRailSize", width, height, width, height);
                lens.setFloatUniform("uDensity", d);
            }
            if (layout || lastProgress != progress) {
                lastProgress = progress;
                marks.setFloatUniform("uProgress", (float) progress);
                lens.setInputShader("uRail", marks);
                lens.setFloatUniform("uLens", cursor - radius, y - radius, 2 * radius, 2 * radius);
            }
            if (layout || lastRefraction != refraction) {
                lastRefraction = refraction;
                lens.setFloatUniform("uDepth", d * 3.6f * refraction / 100f);
            }
            canvas.drawRect(lo - 3 * d, y - 7 * d, hi + 3 * d, y + 7 * d, marksPaint);
            canvas.drawRect(cursor - radius, y - radius, cursor + radius, y + radius, lensPaint);
        }
    }

    /** One local pass refracts the field bevel and the animated pointer over the same artwork. */
    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    static final class FieldLens {
        private final RuntimeShader source, lens;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private final float[] scalar = new float[1], size = new float[4], position = new float[4];
        private Bitmap field, reference;
        private int amount = -1, previousDepth = -1;
        private float width;

        FieldLens(Context context) throws IOException {
            String mix = "uniform shader base; uniform shader graded; uniform float amount;"
                    + "half4 main(float2 p) { return mix(base.eval(p), graded.eval(p), amount); }";
            // The same older Skia compatibility as the lens program.
            source = compileLens(mix, mix.replace("base.eval(", "sample(base, ").replace("graded.eval(", "sample(graded, "));
            lens = compileLens(readAsset(context, "phoenix/palette/r2/optics/field-glass.agsl"));
            density = context.getResources().getDisplayMetrics().density;
            scalar[0] = density;
            lens.setFloatUniform("uDensity", scalar);
            paint.setShader(lens);
        }

        void draw(Canvas canvas, RectF region, Bitmap nextField, Bitmap nextReference, int alpha,
                  float x, float y, float expansion, int depth) {
            boolean newArtwork = field != nextField || reference != nextReference;
            if (newArtwork) {
                field = nextField;
                reference = nextReference;
                source.setInputShader("base", art(reference));
                source.setInputShader("graded", art(field));
            }
            if (newArtwork || alpha != amount) {
                amount = alpha;
                scalar[0] = alpha / 255f;
                source.setFloatUniform("amount", scalar);
                lens.setInputShader("uRail", source);
            }
            if (newArtwork || width != region.width() || size[1] != region.height()) {
                width = region.width();
                size[0] = width;
                size[1] = region.height();
                size[2] = field.getWidth();
                size[3] = field.getHeight();
                lens.setFloatUniform("uRailSize", size);
            }
            if (depth != previousDepth) {
                previousDepth = depth;
                scalar[0] = density * 5.5f * depth / 100f;
                lens.setFloatUniform("uDepth", scalar);
            }
            position[0] = x - region.left;
            position[1] = y - region.top;
            position[2] = density * (14 + 20 * expansion);
            position[3] = expansion;
            lens.setFloatUniform("uPress", position);
            int saved = canvas.save();
            canvas.translate(region.left, region.top);
            canvas.drawRect(0, 0, width, region.height(), paint);
            canvas.restoreToCount(saved);
        }

        private static BitmapShader art(Bitmap bitmap) {
            BitmapShader input = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            input.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            return input;
        }
    }

    void setTrackSize(int width, int height, float density) {
        if (width <= 0 || height <= 0 || (track.width() == width && track.height() == height && this.density == density)) {
            return;
        }
        track.set(0, 0, width, height);
        this.density = density;
        float scale = Math.min(1f, Math.min(MAX_TEXTURE_WIDTH / (float) width, MAX_TEXTURE_HEIGHT / (float) height));
        Bitmap texture = Bitmap.createBitmap(Math.max(1, Math.round(width * scale)),
                Math.max(1, Math.round(height * scale)), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(texture);
        canvas.scale(texture.getWidth() / (float) width, texture.getHeight() / (float) height);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new LinearGradient(0, 0, 0, height,
                new int[] {0xef282726, 0xe61c1b1a, 0xf0191919}, null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(track, height * .5f, height * .5f, paint);
        paint.setShader(new LinearGradient(0, 0, 0, height,
                new int[] {0x00b5b0ad, 0x4cb5b0ad, 0x00b5b0ad}, null, Shader.TileMode.CLAMP));
        paint.setStrokeWidth(density);
        canvas.drawLine(width * .5f, height * .2f, width * .5f, height * .8f, paint);
        bindRail(texture, width, height, density);
        rail = texture;
    }

    boolean draw(Canvas canvas, float railTop, float lensLeft, float lensTop, int lensWidth, int lensHeight) {
        if (rail == null) return false;
        int saved = canvas.save();
        canvas.translate(0, railTop);
        canvas.drawBitmap(rail, null, track, railPaint);
        if (lensWidth > 0 && lensHeight > 0) {
            float right = lensLeft + lensWidth;
            float bottom = lensTop + lensHeight;
            if (lens.left != lensLeft || lens.top != lensTop || lens.right != right || lens.bottom != bottom) {
                lens.set(lensLeft, lensTop, right, bottom);
                positionLens(lensLeft, lensTop, lensWidth, lensHeight);
            }
            canvas.drawRect(lens, lensPaint);
        }
        canvas.restoreToCount(saved);
        return true;
    }

    abstract void bindRail(Bitmap texture, int width, int height, float density);
    abstract void positionLens(float left, float top, float width, float height);

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private static final class Api33 extends PaletteLensOptics {
        private final RuntimeShader shader;

        Api33(String source) { this(compileLens(source)); }

        private Api33(RuntimeShader shader) {
            super(shader);
            this.shader = shader;
        }

        @Override void bindRail(Bitmap texture, int width, int height, float density) {
            BitmapShader input = new BitmapShader(texture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            input.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            shader.setInputShader("uRail", input);
            shader.setFloatUniform("uRailSize", width, height, texture.getWidth(), texture.getHeight());
            shader.setFloatUniform("uDensity", density);
            shader.setFloatUniform("uDepth", density * 3.6f);
        }

        @Override void positionLens(float left, float top, float width, float height) {
            shader.setFloatUniform("uLens", left, top, width, height);
        }
    }
}
