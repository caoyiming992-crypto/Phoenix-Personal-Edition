package org.phoenixpersonal.gr.palette;

import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;

/** Refraction at a rounded lip, sampling only the supplied preview image. */
final class PreviewGlassOptics {
    private static final String SOURCE =
            "uniform shader scene;\n"
            + "uniform float4 preview;\n"
            + "uniform float4 card;\n"
            + "uniform float2 imageSize;\n"
            + "// radius, density, refraction strength, opacity\n"
            + "uniform float4 material;\n"
            + "uniform float rim;\n"
            + "half4 main(float2 p) {\n"
            + "    float2 size = card.zw - card.xy;\n"
            + "    float r = min(material.x, min(size.x, size.y) * 0.5);\n"
            + "    float2 q = p - (card.xy + size * 0.5);\n"
            + "    float2 rounded = abs(q) - size * 0.5 + r;\n"
            + "    float sd = length(max(rounded, 0.0)) + min(max(rounded.x, rounded.y), 0.0) - r;\n"
            + "    float d = max(-sd, 0.0);\n"
            + "    float band = (rim > 0.5 ? 10.0 : 14.0) * material.y;\n"
            + "    float lip = 1.0 - smoothstep(0.0, band, d);\n"
            + "    float2 corner = max(rounded, 0.0);\n"
            + "    float2 axis = rounded.x > rounded.y ? float2(1, 0) : float2(0, 1);\n"
            + "    float2 normal = sign(q) * (length(corner) > 0.001 ? normalize(corner) : axis);\n"
            + "    float offset = sin(lip * 1.570796) * (rim > 0.5 ? 10.0 : 14.0) * material.y * material.z;\n"
            + "    float2 point = p - normal * offset;\n"
            + "    float2 uv = (point - preview.xy) / (preview.zw - preview.xy);\n"
            + "    // In the partitioned layout mirror a nearby edge of the real preview into the rail.\n"
            + "    uv = clamp(1.0 - abs(mod(uv, 2.0) - 1.0), 0.0, 1.0);\n"
            + "    half3 color = scene.eval(uv * imageSize).rgb;\n"
            + "    float glint = pow(lip, 4.0) * max(dot(normal, float2(-0.48, -0.88)), 0.0);\n"
            + "    if (rim < 0.5) color *= half(0.44 + 0.12 * lip);\n"
            + "    color = mix(color, half3(1), half(0.26 * glint));\n"
            + "    float alpha = material.w * (rim > 0.5 ? lip * 0.88 : 0.91);\n"
            + "    return half4(color * half(alpha), half(alpha));\n"
            + "}\n";

    private final RuntimeShader shader = new RuntimeShader(SOURCE);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    PreviewGlassOptics() {
        paint.setShader(shader);
    }

    void draw(Canvas canvas, BitmapShader scene, int width, int height, RectF preview, RectF region,
              float radius, float density, float depth, float alpha, boolean rim) {
        shader.setInputShader("scene", scene);
        shader.setFloatUniform("imageSize", width, height);
        shader.setFloatUniform("preview", preview.left, preview.top, preview.right, preview.bottom);
        shader.setFloatUniform("card", region.left, region.top, region.right, region.bottom);
        shader.setFloatUniform("material", radius, density, depth, alpha);
        shader.setFloatUniform("rim", rim ? 1f : 0f);
        if (!rim) {
            canvas.drawRoundRect(region, radius, radius, paint);
            return;
        }
        // Limit fragment work to the lip. The center stays the untouched OEM Surface.
        int save = canvas.save();
        try {
            float band = 10 * density;
            if (region.width() > 2 * band && region.height() > 2 * band) {
                canvas.clipOutRect(region.left + band + radius, region.top + band,
                        region.right - band - radius, region.bottom - band);
                canvas.clipOutRect(region.left + band, region.top + band + radius,
                        region.right - band, region.bottom - band - radius);
            }
            canvas.drawRoundRect(region, radius, radius, paint);
        } finally {
            canvas.restoreToCount(save);
        }
    }
}
