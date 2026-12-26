package org.phoenixpersonal.gr.capture;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.os.Looper;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.Consumer;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.runtime.CameraPaletteRuntime;

/** Route C. Full Camera only, with a paired Qualcomm M0 request and result. */
public final class CameraJpegCapture {
    private static final String TAG = "PhoenixStillLook";
    private static final int MAX_PIXELS = 20_000_000;
    public static final int OUTPUT_JPEG_QUALITY = 96;
    private static final AcceptedStill SHOTS = new AcceptedStill();

    private CameraJpegCapture() { }

    public static AcceptedStill.Dispatch begin(Object camera, Object module, Object parameters) {
        PreviewRevisions.Request look = CameraPaletteHost.freezeAccepted(module);
        if (look != null && !look.dynamic) look = null;
        if (look != null && !CameraPaletteRuntime.ordinaryStill(module, look.session)) {
            CameraPaletteHost.captureUnavailable(look, "native optical route or capture mode changed");
            look = null;
        }
        return SHOTS.begin(camera, parameters, look);
    }

    public static void end(AcceptedStill.Dispatch dispatch) {
        SHOTS.end(dispatch);
        if (dispatch.look != null && !dispatch.claimed) {
            CameraPaletteHost.captureUnavailable(dispatch.look, "unsupported native still branch");
        }
    }

    public static AcceptedStill.Ticket take(Object camera, Object parameters) {
        return SHOTS.take(camera, parameters);
    }

    public static void bind(AcceptedStill.Ticket ticket, Object task) {
        if (ticket != null) ticket.bind(task);
    }

    public static void confirmOriginal(AcceptedStill.Ticket ticket, long nativeSnapshot, int originalId) {
        if (ticket != null) ticket.confirmOriginal(nativeSnapshot, originalId);
    }

    public static boolean allowEarlySave(AcceptedStill.Ticket ticket, boolean recovery) {
        return ticket == null || ticket.earlySave(recovery);
    }

    public static byte[] replace(Context context, AcceptedStill.Ticket ticket, Object task, byte[] jpeg,
                                 boolean ordinaryOutput) {
        if (ticket == null || !ticket.consume(task)) return jpeg;
        if (!ticket.originalInput() || !ordinaryOutput || Looper.myLooper() == Looper.getMainLooper()
                || !ticket.beginGrading()) {
            CameraPaletteHost.captureUnavailable(ticket.look, "unsupported JPEG input or callback thread");
            return jpeg;
        }
        try {
            return grade(context, ticket.look.recipe, jpeg);
        } catch (IOException | RuntimeException | OutOfMemoryError error) {
            ticket.releaseGrading();
            Log.w(TAG, "Revision " + ticket.look.revision, error);
            CameraPaletteHost.captureUnavailable(ticket.look, "original JPEG preserved after grading failure");
            return jpeg;
        }
    }

    /** The M0 caller keeps the ticket monitor through the native setter. */
    public static byte[] commit(AcceptedStill.Ticket ticket, byte[] source, byte[] graded) {
        if (source == graded || ticket.canReplace()) return graded;
        CameraPaletteHost.captureUnavailable(ticket.look, "OEM recovery image preserved");
        return source;
    }

    static byte[] grade(Context context, ColorRecipe recipe, byte[] source) throws IOException {
        return grade(context, recipe, source, StillPixelGrade.BALANCED);
    }

    static byte[] grade(Context context, ColorRecipe recipe, byte[] source, int quality) throws IOException {
        return gradeImage(context, recipe, source, quality, stage -> {}).jpeg;
    }

    static final class GradedImage {
        final int width, height;
        final byte[] jpeg;
        GradedImage(int width, int height, byte[] jpeg) { this.width=width; this.height=height; this.jpeg=jpeg; }
    }

    static GradedImage gradeImage(Context context, ColorRecipe recipe, byte[] source, int quality,
                                  Consumer<String> stages) throws IOException {
        return gradeImage(source, stages, OUTPUT_JPEG_QUALITY, () -> StillPixelGrade.prepare(recipe, quality, () -> loadBase(context, recipe)));
    }

    interface Transform { StillPixelGrade get() throws IOException; }

    static GradedImage gradeImage(byte[] source, Consumer<String> stages, int jpegQuality, Transform accepted) throws IOException {
        JpegEnvelope input = JpegEnvelope.inspect(source);
        if ((long) input.width * input.height > MAX_PIXELS) throw new IOException("JPEG resolution outside supported range");
        Bitmap bitmap = decode(source, true);
        try {
            if (!bitmap.isMutable() || bitmap.getWidth() != input.width || bitmap.getHeight() != input.height) {
                throw new IOException("JPEG decoder dimensions or buffer changed");
            }
            stages.accept("decode");
            StillPixelGrade transform = accepted.get();
            stages.accept("prepare");
            int stripeHeight = Math.min(input.height, Math.max(1, 65536 / input.width));
            int[] stripe = new int[stripeHeight * input.width];
            for (int y = 0; y < input.height; y += stripeHeight) {
                int rows = Math.min(stripeHeight, input.height - y);
                bitmap.getPixels(stripe, 0, input.width, 0, y, input.width, rows);
                transform.apply(stripe, rows * input.width);
                bitmap.setPixels(stripe, 0, input.width, 0, y, input.width, rows);
            }
            stages.accept("color");
            int tw = Math.max(1, 64 * input.width / Math.max(input.width, input.height));
            int th = Math.max(1, 64 * input.height / Math.max(input.width, input.height));
            byte[] thumbnail = thumbnail(bitmap, tw, th);
            ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(source.length, 1024 * 1024));
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, output)) {
                throw new IOException("JPEG re-encode failed");
            }
            byte[] jpeg = input.replacePixels(output.toByteArray(), thumbnail, tw, th);
            stages.accept("encode");
            return new GradedImage(input.width, input.height, jpeg);
        } finally {
            bitmap.recycle();
        }
    }

    private static byte[] thumbnail(Bitmap photo, int width, int height) {
        Bitmap small = Bitmap.createScaledBitmap(photo, width, height, true);
        try {
            int[] pixels = new int[width * height];
            small.getPixels(pixels, 0, width, 0, 0, width, height);
            byte[] rgb = new byte[3 * pixels.length];
            for (int i = 0; i < pixels.length; i++) {
                rgb[3 * i] = (byte) (pixels[i] >>> 16);
                rgb[3 * i + 1] = (byte) (pixels[i] >>> 8);
                rgb[3 * i + 2] = (byte) pixels[i];
            }
            return rgb;
        } finally {
            if (small != photo) small.recycle();
        }
    }

    static int[] loadBase(Context context, ColorRecipe recipe) throws IOException {
        if (recipe.baseLutId == null) return null;
        try (InputStream stream = CameraPaletteHost.openAtlas(context, recipe)) {
            return PreviewExperiment.verifiedBase(stream, recipe.baseLutSha256);
        }
    }

    private static Bitmap decode(byte[] bytes, boolean mutable) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inScaled = false;
        options.inMutable = mutable;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null) throw new IOException("Could not decode image");
        ColorSpace color = bitmap.getColorSpace();
        if (color == null || !color.isSrgb()) {
            bitmap.recycle();
            throw new IOException("Image is outside the supported sRGB domain");
        }
        return bitmap;
    }

}
