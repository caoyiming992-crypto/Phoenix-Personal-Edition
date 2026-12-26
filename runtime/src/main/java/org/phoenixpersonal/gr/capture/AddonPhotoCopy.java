package org.phoenixpersonal.gr.capture;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.widget.Toast;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.phoenixpersonal.gr.palette.CameraDiagnostics;
import org.phoenixpersonal.gr.palette.CameraUiOptions;
import org.phoenixpersonal.gr.palette.CameraDiagnostics.Stage;

/** Each approved JPEG or Motion Photo is published in its own verified pending row. */
public final class AddonPhotoCopy {
    private static final int MAX_BYTES = 24 * 1024 * 1024;
    private static final int MAX_MOTION_BYTES = 40 * 1024 * 1024;
    private static final String TAG = "PhoenixStillCopy";
    private static final String[] COLUMNS = {"is_pending", "is_trashed", "mime_type", "owner_package_name",
            "relative_path", "_display_name", "_size", "datetaken", "generation_modified"};
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(3), r -> new Thread(r, "PhoenixStillCopy"));
    private static volatile boolean ready;
    private static boolean requested;
    private static int motionPolicy; // frozen at shutter: 0 OEM, 1/2 copy, 3/4 direct, even nonzero values request stabilization
    private static int quality = StillPixelGrade.BALANCED;

    private AddonPhotoCopy() {}

    public static synchronized void configure(boolean allow, int selectedQuality) {
        configure(allow, selectedQuality, 0, false);
    }

    public static synchronized void configure(boolean allow, int selectedQuality, int output, boolean steady) {
        boolean direct = output == CameraUiOptions.MOTION_DIRECT;
        motionPolicy = output == 0 ? 0 : (direct ? 3 : 1) + (steady ? 1 : 0);
        CameraPaletteHost.setMotionOutput(ready ? motionPolicy : 0);
        requested = allow;
        quality = selectedQuality >= StillPixelGrade.FAST && selectedQuality <= StillPixelGrade.PRECISE
                ? selectedQuality : StillPixelGrade.BALANCED;
        CameraPaletteHost.setCaptureConsumerAvailable(ready && allow);
    }

    public static synchronized void hooksReady() {
        ready = true;
        CameraPaletteHost.setMotionOutput(motionPolicy);
        CameraPaletteHost.setCaptureConsumerAvailable(requested);
    }

    public static synchronized int motionAtShutter() { return ready ? motionPolicy : 0; }
    public static synchronized int qualityAtShutter() { return ready && requested ? quality : -1; }

    public static void enqueue(Context context, PreviewRevisions.Request look, int shotQuality, Uri original, String name) {
        enqueue(context, look, shotQuality, original, name, 0);
    }

    public static void enqueue(Context context, PreviewRevisions.Request look, int shotQuality, Uri original,
                               String name, int motion) {
        try {
            WORK.execute(() -> {
                try {
                    copy(context, look, shotQuality, original, name, stage -> {}, motion);
                    if (motion!=0) CameraDiagnostics.record(Stage.MOTION, motion==2 ? "steady_copy" : "color_copy");
                    CameraDiagnostics.record(Stage.COPY,"published",CameraDiagnostics.revision(look.revision));
                    Log.i(TAG, "Published and verified copy, revision " + look.revision);
                } catch (PublishedReadbackFailure failure) {
                    CameraDiagnostics.error(Stage.COPY,"readback_unconfirmed",failure.getCause(),CameraDiagnostics.revision(look.revision));
                    Log.w(TAG, "Published copy readback unconfirmed, revision " + look.revision);
                    new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(context,
                            "个人副本已发布，未能核实回读。请在相册查看。", Toast.LENGTH_SHORT).show());
                } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                    CameraDiagnostics.error(Stage.COPY,"failed",failure,CameraDiagnostics.revision(look.revision));
                    if (motion!=0) CameraDiagnostics.record(Stage.MOTION,"copy_failed");
                    // Provider exceptions can include private filenames. Report the failure category only.
                    CameraPaletteHost.captureUnavailable(look, "copy failed (" + failure.getClass().getSimpleName() + ")");
                }
            });
        } catch (RejectedExecutionException full) {
            CameraDiagnostics.error(Stage.COPY,"queue_full",full,CameraDiagnostics.revision(look.revision));
            CameraPaletteHost.captureUnavailable(look, "copy queue full");
        }
    }

    static final class PublishedReadbackFailure extends IOException {
        PublishedReadbackFailure(Throwable cause) { super("Published copy readback unconfirmed", cause); }
    }

    private static boolean imageRow(Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme()) || !"media".equals(uri.getAuthority())) return false;
        List<String> path = uri.getPathSegments();
        return path.size() == 4 && "images".equals(path.get(1)) && "media".equals(path.get(2))
                && path.get(3).matches("[1-9][0-9]*") && uri.getQuery() == null && uri.getFragment() == null;
    }

    private static final class Source {
        final String volume, folder;
        final int size;
        final long date, generation;

        Source(ContentResolver resolver, Uri uri, String name) throws IOException {
            if (!imageRow(uri)) throw new IOException("Unexpected source URI");
            try (Cursor row = resolver.query(uri, COLUMNS, null, null, null)) {
                if (row == null || !row.moveToFirst() || row.getCount() != 1 || row.isNull(0) || row.isNull(1)
                        || row.getInt(0) != 0 || row.getInt(1) != 0 || !"image/jpeg".equals(row.getString(2))
                        || !"com.android.camera".equals(row.getString(3)) || !"DCIM/Camera/".equals(row.getString(4))
                        || !name.equals(row.getString(5)) || row.getLong(6) <= 0 || row.getLong(6) > MAX_MOTION_BYTES
                        || row.isNull(8)) throw new IOException("Unpublished or unsupported original");
                folder = row.getString(4);
                size = (int) row.getLong(6);
                date = row.getLong(7);
                generation = row.getLong(8);
                volume = MediaStore.getVolumeName(uri);
            }
            if ("external".equals(volume) || "internal".equals(volume)) throw new IOException("Ambiguous volume");
        }
    }

    private static byte[] read(ContentResolver resolver, Uri uri, int size) throws IOException {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException("Missing stream");
            byte[] data = new byte[size];
            int offset = 0;
            while (offset < size) {
                int count = in.read(data, offset, size - offset);
                if (count <= 0) throw new IOException("Truncated original");
                offset += count;
            }
            if (in.read() != -1) throw new IOException("Growing original");
            return data;
        }
    }

    private static void verify(ContentResolver resolver, Uri uri, byte[] expected) throws IOException {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException("Missing copy stream");
            byte[] block = new byte[16384];
            int offset = 0, count;
            while ((count = in.read(block)) > 0) {
                if (count > expected.length - offset) throw new IOException("Oversize copy");
                for (int i = 0; i < count; i++)
                    if (expected[offset++] != block[i]) throw new IOException("Copy readback differs");
            }
            if (count != -1 || offset != expected.length) throw new IOException("Short copy readback");
        }
    }

    static void copy(Context context, PreviewRevisions.Request look, int shotQuality, Uri original, String name) throws IOException {
        copy(context, look, shotQuality, original, name, stage -> {});
    }

    static void copy(Context context, PreviewRevisions.Request look, int shotQuality, Uri original, String name,
                     Consumer<String> stages) throws IOException {
        copy(context,look,shotQuality,original,name,stages,0);
    }

    static void copy(Context context, PreviewRevisions.Request look, int shotQuality, Uri original, String name,
                     Consumer<String> stages, int motion) throws IOException {
        if (!look.dynamic || name == null) throw new IOException("Missing dynamic shot or original name");
        ContentResolver resolver = context.getContentResolver();
        Source source = new Source(resolver, original, name);
        int limit=motion==0 ? MAX_BYTES : MAX_MOTION_BYTES;
        if (source.size>limit) throw new IOException("Original exceeds byte budget");
        byte[] input = read(resolver, original, source.size);
        int orientation = new ExifInterface(new ByteArrayInputStream(input)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0);
        stages.accept("read_original");
        CameraJpegCapture.GradedImage image = motion==0
                ? CameraJpegCapture.gradeImage(context, look.recipe, input, shotQuality, stages)
                : MotionPhoto.grade(context,look.recipe,input,motion==2,limit,stages);
        byte[] graded = image.jpeg;
        if (graded.length > limit) throw new IOException("Copy exceeds byte budget");
        if (new Source(resolver, original, name).generation != source.generation)
            throw new IOException("Original changed during grading");

        String display = (motion==0 ? "GR_" : "MVIMG_GR_") + UUID.randomUUID() + ".jpg";
        ContentValues values = new ContentValues();
        values.put("_display_name", display);
        values.put("mime_type", "image/jpeg");
        values.put("relative_path", source.folder);
        values.put("is_pending", 1);
        if (source.date > 0) values.put("datetaken", source.date);
        Uri collection = MediaStore.Images.Media.getContentUri(source.volume);
        Uri candidate = resolver.insert(collection, values);
        if (!imageRow(candidate) || !source.volume.equals(MediaStore.getVolumeName(candidate))
                || ContentUris.parseId(candidate) == ContentUris.parseId(original)) {
            throw new IOException("Unexpected insertion receipt");
        }
        // Condition both publication and cleanup on this insertion receipt, private name and pending owner.
        String owned = "is_pending=1 AND owner_package_name=? AND _display_name=?";
        String[] identity = {context.getPackageName(), display};
        try {
            try (Cursor row = resolver.query(candidate, new String[]{"is_pending", "owner_package_name", "_display_name"},
                    null, null, null)) {
                if (row == null || !row.moveToFirst() || row.getCount() != 1 || row.getInt(0) != 1
                        || !identity[0].equals(row.getString(1)) || !display.equals(row.getString(2)))
                    throw new IOException("Pending identity mismatch");
            }
            try (OutputStream out = resolver.openOutputStream(candidate, "w")) {
                if (out == null) throw new IOException("Missing copy output");
                out.write(graded);
            }
            stages.accept("write_pending");
            verify(resolver, candidate, graded);
            inspectPending(resolver, candidate, image, orientation);
            stages.accept("verify_pending");
            if (new Source(resolver, original, name).generation != source.generation)
                throw new IOException("Original changed before publication");
            values.clear();
            values.put("is_pending", 0);
            if (resolver.update(candidate, values, owned, identity) != 1) throw new IOException("Publish refused");
        } catch (IOException | RuntimeException | OutOfMemoryError failure) {
            try { resolver.delete(candidate, owned, identity); }
            catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        try {
            Source saved = new Source(resolver, candidate, display);
            if (saved.size != graded.length) throw new IOException("Published size differs");
            verify(resolver, candidate, graded);
            stages.accept("publish_readback");
        } catch (IOException | RuntimeException | OutOfMemoryError failure) {
            throw new PublishedReadbackFailure(failure);
        }
    }

    private static void inspectPending(ContentResolver resolver, Uri uri, CameraJpegCapture.GradedImage image,
                                       int orientation) throws IOException {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null || new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != orientation)
                throw new IOException("Pending EXIF orientation mismatch");
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException("Pending JPEG unavailable");
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth != image.width || bounds.outHeight != image.height || !"image/jpeg".equals(bounds.outMimeType))
            throw new IOException("Pending JPEG dimensions or MIME mismatch");
        BitmapFactory.Options sampled = new BitmapFactory.Options();
        sampled.inSampleSize = 8;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException("Pending JPEG unavailable");
            Bitmap sample = BitmapFactory.decodeStream(in, null, sampled);
            if (sample == null) throw new IOException("Pending JPEG undecodable");
            try {
                if (sample.getColorSpace() == null || !sample.getColorSpace().isSrgb())
                    throw new IOException("Pending JPEG outside sRGB");
            } finally { sample.recycle(); }
        }
    }
}
