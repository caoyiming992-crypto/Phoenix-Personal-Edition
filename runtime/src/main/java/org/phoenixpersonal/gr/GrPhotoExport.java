package org.phoenixpersonal.gr;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import org.phoenixpersonal.gr.core.Hdf;
import org.phoenixpersonal.gr.core.Lut;
import org.phoenixpersonal.gr.core.Profile;

final class GrPhotoExport {
    static final int PROFILE_LIMIT = 16 * 1024;
    private static final long PHOTO_LIMIT = 64L * 1024 * 1024;
    private static final long WORK_RESERVE = 40L * 1024 * 1024;
    private static final long TEMP_MAX_AGE = 24L * 60 * 60 * 1000;
    private static final String TEMP_PREFIX = "pe02-gr-";

    static final class Capacity extends IOException {
        Capacity() { super("Photo exceeds the available processing budget"); }
    }

    static final class WriteFailure extends IOException {
        final boolean mayHavePartial;

        WriteFailure(Throwable cause, boolean mayHavePartial) {
            super("Unable to save the new document", cause);
            this.mayHavePartial = mayHavePartial;
        }
    }

    static final class Prepared {
        final File file;
        final boolean rendered;

        Prepared(File file, boolean rendered) {
            this.file = file;
            this.rendered = rendered;
        }
    }

    static Prepared prepare(Context context, Uri source, Profile profile) throws IOException {
        File cache = context.getCacheDir();
        File[] old = cache.listFiles((directory, name) -> name.startsWith(TEMP_PREFIX) && name.endsWith(".jpg"));
        if (old != null) for (File file : old) {
            if (file.lastModified() < System.currentTimeMillis() - TEMP_MAX_AGE) file.delete();
        }
        File input = temp(cache);
        File result = null;
        boolean success = false;
        try {
            try (InputStream in = openInput(context.getContentResolver(), source);
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(input))) {
                if (in.read() != 0xff || in.read() != 0xd8) throw new JpegSdr.Unsupported();
                out.write(0xff);
                out.write(0xd8);
                JpegSdr.copy(in, out, PHOTO_LIMIT - 2);
            }
            if (input.length() < 4) throw new JpegSdr.Unsupported();

            String lut = profile.applicableLut();
            boolean hdf = profile.appliesHdf();
            if (lut == null && !hdf) {
                result = input;
                success = true;
                return new Prepared(result, false);
            }

            JpegSdr.Metadata metadata;
            try (InputStream in = new FileInputStream(input)) {
                metadata = JpegSdr.inspect(in);
            }
            result = temp(cache);
            render(context, input, result, metadata, profile, lut, hdf);
            success = true;
            return new Prepared(result, true);
        } finally {
            if (input != result) input.delete();
            if (!success && result != null) result.delete();
        }
    }

    private static void render(Context context, File input, File result, JpegSdr.Metadata metadata,
                               Profile profile, String lut, boolean hdf) throws IOException {
        if (Build.VERSION.SDK_INT < 26) throw new JpegSdr.Unsupported();
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(input.getPath(), bounds);
        if (!"image/jpeg".equals(bounds.outMimeType) || bounds.outColorSpace == null || !bounds.outColorSpace.isSrgb()
                || bounds.outWidth != metadata.width || bounds.outHeight != metadata.height) {
            throw new JpegSdr.Unsupported();
        }
        int width = metadata.width;
        int height = metadata.height;
        long count = (long) width * height;
        Runtime runtime = Runtime.getRuntime();
        long available = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory();
        // Charge the mutable bitmap even where Android backs it with native memory. The HDF
        // grids, LUT, one transfer row and codec working memory share the existing reserve.
        if (!Hdf.supportsSize(width, height)
                || Integer.BYTES * count + WORK_RESERVE > available) throw new Capacity();

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inMutable = true;
        Bitmap bitmap = BitmapFactory.decodeFile(input.getPath(), options);
        if (bitmap == null) throw new JpegSdr.Unsupported();
        File encoded = null;
        try {
            if (bitmap.getWidth() != width || bitmap.getHeight() != height || bitmap.getConfig() != Bitmap.Config.ARGB_8888
                    || bitmap.getColorSpace() == null || !bitmap.getColorSpace().isSrgb()
                    || (Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap())) throw new JpegSdr.Unsupported();
            applyPixels(context.getAssets(), bitmap, profile, lut, hdf);
            encoded = temp(context.getCacheDir());
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(encoded))) {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 98, out)) throw new IOException("JPEG encoding failed");
            }
            if (encoded.length() > PHOTO_LIMIT) throw new Capacity();
            try (InputStream in = new BufferedInputStream(new FileInputStream(encoded));
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(result))) {
                JpegSdr.writeWithMetadata(in, out, metadata);
            }
        } finally {
            bitmap.recycle();
            if (encoded != null) encoded.delete();
        }
    }

    private static void applyPixels(AssetManager assets, Bitmap bitmap, Profile profile, String lut, boolean hdf)
            throws IOException {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] atlas = lut == null ? null : readLut(assets, lut);
        Hdf.Rows rows = new Hdf.Rows() {
            @Override public void read(int y, int[] row) {
                bitmap.getPixels(row, 0, width, 0, y, width, 1);
            }

            @Override public void write(int y, int[] row) {
                if (atlas != null) Lut.apply(row, atlas, profile.lutPercent);
                bitmap.setPixels(row, 0, width, 0, y, width, 1);
            }
        };
        if (hdf) {
            Hdf.applyRows(width, height, profile.hdfPercent, profile.preset, rows);
        } else {
            int[] row = new int[width];
            for (int y = 0; y < height; y++) {
                rows.read(y, row);
                rows.write(y, row);
            }
        }
    }

    private static int[] readLut(AssetManager assets, String style) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inScaled = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try (InputStream in = assets.open("pe02/" + style + ".png")) {
            Bitmap atlas = BitmapFactory.decodeStream(in, null, options);
            if (atlas == null) throw new IOException("Can't decode the selected LUT");
            try {
                if (atlas.getWidth() != 512 || atlas.getHeight() != 512) throw new IOException("Invalid LUT dimensions");
                int[] pixels = new int[512 * 512];
                atlas.getPixels(pixels, 0, 512, 0, 0, 512, 512);
                return pixels;
            } finally {
                atlas.recycle();
            }
        }
    }

    static Profile readProfile(Context context, Uri source) throws IOException {
        try (InputStream in = openInput(context.getContentResolver(), source)) {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            JpegSdr.copy(in, body, PROFILE_LIMIT);
            return Profile.parse(StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(body.toByteArray())).toString());
        }
    }

    static void writePhoto(Context context, Uri original, Uri destination, Prepared prepared) throws IOException {
        try (InputStream in = new FileInputStream(prepared.file)) {
            writeDocument(context, original, destination, in, PHOTO_LIMIT + 2L * 1024 * 1024);
        }
    }

    static void writeProfile(Context context, Uri destination, Profile profile) throws IOException {
        byte[] body = (profile.encode() + "\n").getBytes(StandardCharsets.UTF_8);
        writeDocument(context, null, destination, new java.io.ByteArrayInputStream(body), PROFILE_LIMIT);
    }

    private static void writeDocument(Context context, Uri original, Uri destination, InputStream in, long limit)
            throws IOException {
        ContentResolver resolver = context.getContentResolver();
        if (!isContent(destination) || !DocumentsContract.isDocumentUri(context, destination)
                || sameDocument(resolver, original, destination)) {
            throw new WriteFailure(null, false);
        }
        boolean writing = false;
        // ACTION_CREATE_DOCUMENT creates a new entry. Validate the held, non-truncating descriptor
        // before writing, including when distinct URI authorities point to the same backing file.
        try (ParcelFileDescriptor output = resolver.openFileDescriptor(destination, "rw")) {
            if (output == null || output.getStatSize() != 0) {
                throw new IOException("Document provider did not confirm an empty destination");
            }
            try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(output)) {
                writing = true;
                JpegSdr.copy(in, out, limit);
                out.flush();
                output.getFileDescriptor().sync();
            }
        } catch (IOException | RuntimeException error) {
            throw new WriteFailure(error, writing);
        }
    }

    private static boolean sameDocument(ContentResolver resolver, Uri original, Uri destination) {
        if (original == null) return false;
        if (original.equals(destination)) return true;
        if (original.getAuthority() != null && original.getAuthority().equals(destination.getAuthority())) {
            try {
                if (DocumentsContract.getDocumentId(original).equals(DocumentsContract.getDocumentId(destination))) return true;
            } catch (IllegalArgumentException ignored) {
                // Some read-only picker URIs are not DocumentsProvider document URIs.
            }
        }
        try {
            Uri originalCanonical = resolver.canonicalize(original);
            Uri destinationCanonical = resolver.canonicalize(destination);
            return originalCanonical != null && originalCanonical.equals(destinationCanonical);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static boolean isContent(Uri uri) {
        return uri != null && ContentResolver.SCHEME_CONTENT.equals(uri.getScheme());
    }

    private static InputStream openInput(ContentResolver resolver, Uri uri) throws IOException {
        if (!isContent(uri)) throw new IOException("Expected a document URI");
        InputStream in = resolver.openInputStream(uri);
        if (in == null) throw new IOException("Unable to open the selected document");
        return new BufferedInputStream(in);
    }

    private static File temp(File cache) throws IOException {
        return File.createTempFile(TEMP_PREFIX, ".jpg", cache);
    }

    static Prepared staged(Context context, String name, boolean rendered) {
        if (name == null || !name.matches("pe02-gr-[A-Za-z0-9-]+\\.jpg")) return null;
        File file = new File(context.getCacheDir(), name);
        return file.isFile() ? new Prepared(file, rendered) : null;
    }
}
