package org.phoenixpersonal.gr.capture;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.Executors;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.color.LutCompiler;
import org.phoenixpersonal.gr.nativecapture.CaptureStyle;

/** Explicit build-only SDR preview support for the existing Cu/k renderer and its PE02 atlas. */
public final class PreviewExperiment {
    private static final String TAG = "PE03PreviewExperiment";
    private static final int SIZE = 512;
    private static final PreviewRevisions<Bitmap> STATE = new PreviewRevisions<>();
    private static final LatestBake<Bake> WORKER = new LatestBake<>(
            Executors.newSingleThreadExecutor(r -> new Thread(r, "PE03-preview-bake")),
            PreviewExperiment::bake);
    private static volatile Session current;

    private PreviewExperiment() {}

    public static final class Session {
        private final Context app;
        private final Object renderer;
        private final PreviewRevisions.Session key;
        private int[] base;
        private String digest;

        private Session(Context app, Object renderer, PreviewRevisions.Session key) {
            this.app = app;
            this.renderer = renderer;
            this.key = key;
        }
    }

    private static final class Bake {
        final Session session;
        final PreviewRevisions.Request request;

        Bake(Session session, PreviewRevisions.Request request) {
            this.session = session;
            this.request = request;
        }
    }

    /**
     * The isolated caller owns mode, lens and format validation and must reopen the session when
     * one of those values changes. The ordinary camera candidate contains no experiment caller.
     */
    public static synchronized Session openConfirmedSdr(Context context, Object renderer,
            int nativeEffectId, String physicalLensId) {
        CaptureStyle style = CaptureStyle.fromNativeId(nativeEffectId);
        if (style == null || renderer == null || !"com.android.camera".equals(context.getPackageName())) {
            throw new IllegalArgumentException("Requires a confirmed Camera PE02-R1 SDR still preview");
        }
        current = new Session(context.getApplicationContext(), renderer, STATE.begin(style, physicalLensId));
        return current;
    }

    public static synchronized boolean submit(Session origin, ColorRecipe recipe) {
        if (origin == null || origin != current) return false;
        PreviewRevisions.Request request = STATE.submit(origin.key, recipe);
        if (request.dynamic) WORKER.submit(new Bake(origin, request));
        return true;
    }

    public static synchronized void close(Session origin) {
        if (origin == null || origin != current) return;
        current = null;
        STATE.close(origin.key);
    }

    public static synchronized void onDetach(Object renderer) {
        Session value = current;
        if (value != null && value.renderer == renderer) close(value);
    }

    public static PreviewRevisions.Decision decision(Session origin, int nativeEffectId, int nativeDegree) {
        return STATE.decision(origin == null ? null : origin.key, nativeEffectId, nativeDegree);
    }

    // Called only from Cu/i's existing Candy-renderer path, before its stock setup order.
    public static Bitmap candidate(Object renderer, String token, int degree) {
        Session value = current;
        if (value == null || value.renderer != renderer || !value.key.style.token().equals(token)) return null;
        PreviewRevisions.Frame<Bitmap> frame = STATE.forPreview(value.key, degree);
        return frame == null ? null : frame.asset;
    }

    public static boolean canBind(Object renderer, Bitmap atlas) {
        Session value = current;
        return value != null && value.renderer == renderer && STATE.canBind(value.key, atlas);
    }

    public static void onBound(Object renderer, Bitmap atlas, boolean success) {
        Session value = current;
        if (value == null || value.renderer != renderer) return;
        if (atlas == null) {
            STATE.unbound(value.key);
            return;
        }
        PreviewRevisions.Frame<Bitmap> frame = STATE.latest(value.key);
        if (frame == null || frame.asset != atlas) return;
        if (success) {
            STATE.bound(value.key, frame);
        } else {
            STATE.fail(frame.request);
            Log.w(TAG, "CandySDK rejected preview atlas at revision " + frame.request.revision);
        }
    }

    private static void bake(Bake work) {
        Session value = work.session;
        PreviewRevisions.Request request = work.request;
        if (current != value) return;
        try {
            loadBase(value);
            if (!value.digest.equals(request.recipe.baseLutSha256)) {
                throw new IOException("Recipe atlas digest differs from the active PE02-R1 resource");
            }
            int[] pixels = LutCompiler.bake64(request.recipe.params, value.base);
            Bitmap atlas = Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888);
            if (!STATE.publish(request, atlas)) atlas.recycle();
        } catch (IOException | RuntimeException error) {
            STATE.fail(request);
            Log.w(TAG, "Could not prepare revision " + request.revision, error);
        }
    }

    private static void loadBase(Session value) throws IOException {
        if (value.base != null) return;
        int resource = value.app.getResources().getIdentifier(value.key.style.token(), "raw", value.app.getPackageName());
        try (InputStream input = value.app.getResources().openRawResource(resource)) {
            byte[] png = readAtlas(input);
            value.base = decodeAtlas(png);
            value.digest = sha256(png);
        }
    }

    static int[] verifiedBase(InputStream input, String expectedDigest) throws IOException {
        return pixelsOf(verifiedBitmap(input, expectedDigest));
    }

    static Bitmap verifiedBitmap(InputStream input, String expectedDigest) throws IOException {
        byte[] png = readAtlas(input);
        if (!expectedDigest.equals(sha256(png))) throw new IOException("LUT does not match recipe SHA-256");
        return decodeBitmap(png);
    }

    static byte[] readAtlas(InputStream input) throws IOException {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[8192];
            int length;
            while ((length = input.read(chunk)) != -1) {
                if (output.size() + length > 1024 * 1024) throw new IOException("Unexpected PE02-R1 atlas size");
                output.write(chunk, 0, length);
            }
            return output.toByteArray();
        }
    }

    static int[] decodeAtlas(byte[] png) throws IOException {
        return pixelsOf(decodeBitmap(png));
    }

    private static Bitmap decodeBitmap(byte[] png) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inScaled = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeByteArray(png, 0, png.length, options);
        if (decoded == null) throw new IOException("Could not decode PE02-R1 atlas");
        if (decoded.getWidth() != SIZE || decoded.getHeight() != SIZE) {
            decoded.recycle();
            throw new IOException("Expected a 512×512 PE02-R1 atlas");
        }
        return decoded;
    }

    private static int[] pixelsOf(Bitmap decoded) {
        try {
            return copyPixels(decoded);
        } finally {
            decoded.recycle();
        }
    }

    static int[] copyPixels(Bitmap decoded) {
        int[] pixels = new int[SIZE * SIZE];
        decoded.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE);
        return pixels;
    }

    static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder value = new StringBuilder(64);
            for (byte b : digest) {
                value.append(Character.forDigit((b & 0xff) >>> 4, 16));
                value.append(Character.forDigit(b & 0xf, 16));
            }
            return value.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new AssertionError("SHA-256 unavailable", error);
        }
    }
}
