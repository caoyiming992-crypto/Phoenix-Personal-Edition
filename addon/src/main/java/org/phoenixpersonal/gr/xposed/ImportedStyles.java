package org.phoenixpersonal.gr.xposed;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.phoenixpersonal.gr.addon.CubePack;

final class ImportedStyles {
    private final FrozenPhotoPorts ports;

    ImportedStyles(FrozenPhotoPorts ports) { this.ports = ports; }

    Map<CubePack, String> verified(Context context, List<String> values) throws ReflectiveOperationException {
        Map<CubePack, String> choices = new EnumMap<>(CubePack.class);
        for (String value : values) {
            CubePack cube = match(context, value);
            if (cube != null) choices.putIfAbsent(cube, value);
        }
        return choices;
    }

    CubePack match(Context context, String value) throws ReflectiveOperationException {
        String token = ports.customToken(value);
        if (token == null) return null;
        int slot = (Integer) ports.slotForToken.invoke(null, token);
        if (slot == 0) return null;
        CubePack cube = CubePack.forImportedName((String) ports.slotName.invoke(null, context, slot));
        if (cube == null) return null;
        String path = (String) ports.pathForToken.invoke(null, context, token);
        return path != null && cube.rgbSha256().equals(pixelDigest(path)) ? cube : null;
    }

    private static String pixelDigest(String path) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inScaled = false;
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, options);
        if (options.outWidth != 512 || options.outHeight != 512 || !"image/png".equals(options.outMimeType)) return null;
        options.inJustDecodeBounds = false;
        Bitmap bitmap = BitmapFactory.decodeFile(path, options);
        if (bitmap == null) return null;
        try {
            if (bitmap.getWidth() != 512 || bitmap.getHeight() != 512) return null;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            int[] row = new int[512];
            byte[] rgb = new byte[512 * 3];
            for (int y = 0; y < 512; y++) {
                bitmap.getPixels(row, 0, 512, 0, y, 512, 1);
                for (int x = 0; x < 512; x++) {
                    int argb = row[x];
                    if (argb >>> 24 != 255) return null;
                    rgb[3 * x] = (byte) (argb >>> 16);
                    rgb[3 * x + 1] = (byte) (argb >>> 8);
                    rgb[3 * x + 2] = (byte) argb;
                }
                digest.update(rgb);
            }
            char[] hex = new char[64];
            byte[] bytes = digest.digest();
            for (int i = 0; i < bytes.length; i++) {
                hex[2 * i] = Character.forDigit((bytes[i] >>> 4) & 15, 16);
                hex[2 * i + 1] = Character.forDigit(bytes[i] & 15, 16);
            }
            return new String(hex);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        } finally {
            bitmap.recycle();
        }
    }
}
