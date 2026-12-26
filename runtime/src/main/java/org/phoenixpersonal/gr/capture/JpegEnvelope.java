package org.phoenixpersonal.gr.capture;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Parses one baseline SDR JPEG and transplants its legal metadata around replacement pixels. */
final class JpegEnvelope {
    private static final byte[] EXIF = {'E', 'x', 'i', 'f', 0, 0};
    private static final byte[] JFIF = {'J', 'F', 'I', 'F', 0};
    private static final byte[] ICC = {'I', 'C', 'C', '_', 'P', 'R', 'O', 'F', 'I', 'L', 'E', 0};
    private static final byte[] ADOBE = {'A', 'd', 'o', 'b', 'e'};
    private static final int APP0 = 0xe0;
    private static final int APP1 = 0xe1;
    private static final int APP2 = 0xe2;
    private static final int APP14 = 0xee;
    private static final int COMMENT = 0xfe;

    final int width;
    final int height;
    private final List<Part> parts;
    private final byte[] bytes;

    private static final class Part {
        final int marker;
        final int start;
        final int end;

        Part(int marker, int start, int end) {
            this.marker = marker;
            this.start = start;
            this.end = end;
        }

        boolean metadata() {
            return (marker >= APP0 && marker <= 0xef) || marker == COMMENT;
        }

        void write(ByteArrayOutputStream output, byte[] source) {
            output.write(source, start, end - start);
        }
    }

    private JpegEnvelope(int width, int height, byte[] bytes, List<Part> parts) {
        this.width = width;
        this.height = height;
        this.bytes = bytes;
        this.parts = parts;
    }

    static JpegEnvelope inspect(byte[] bytes) throws IOException {
        require(bytes != null && bytes.length > 4 && u(bytes, 0) == 255 && u(bytes, 1) == 0xd8,
                "Missing JPEG start");
        int width = 0;
        int height = 0;
        boolean exif = false;
        boolean jfif = false;
        boolean adobe = false;
        int iccSize = 0;
        boolean[] iccParts = new boolean[256];
        List<Part> parts = new ArrayList<>();
        int at = 2;
        while (at < bytes.length - 3) {
            require(u(bytes, at) == 255, "Missing segment marker");
            int marker = u(bytes, at + 1);
            int length = be16(bytes, at + 2);
            require(length >= 2 && length <= bytes.length - at - 2, "Truncated JPEG segment");
            int end = at + 2 + length;
            int data = at + 4;
            if (marker == 0xda) {
                require(width > 0 && height > 0 && length == 12 && u(bytes, data) == 3, "Unsupported JPEG scan");
                checkScan(bytes, end);
                for (int i = 1; i <= iccSize; i++) require(iccParts[i], "Incomplete ICC profile");
                parts.add(new Part(marker, at, bytes.length));
                return new JpegEnvelope(width, height, bytes, parts);
            }
            switch (marker) {
                case 0xc0:
                    require(width == 0 && length == 17 && u(bytes, data) == 8 && u(bytes, data + 5) == 3,
                            "Expected one 8-bit three-channel baseline JPEG frame");
                    height = be16(bytes, data + 1);
                    width = be16(bytes, data + 3);
                    require(width > 0 && height > 0, "Empty frame");
                    break;
                case APP0:
                    require(!jfif && length == 16 && prefix(bytes, data, end, JFIF)
                            && u(bytes, data + 12) == 0 && u(bytes, data + 13) == 0, "Unsupported JFIF metadata");
                    jfif = true;
                    break;
                case APP1:
                    require(!exif && prefix(bytes, data, end, EXIF), "Non-EXIF APP1 or multiple EXIF segments");
                    exif = true;
                    break;
                case APP2:
                    require(prefix(bytes, data, end, ICC) && length > 16, "Non-ICC APP2 metadata");
                    int index = u(bytes, data + ICC.length);
                    int count = u(bytes, data + ICC.length + 1);
                    require(index > 0 && index <= count && !iccParts[index] && (iccSize == 0 || count == iccSize),
                            "Invalid ICC chunk sequence");
                    iccParts[index] = true;
                    iccSize = count;
                    break;
                case APP14:
                    require(!adobe && length == 14 && prefix(bytes, data, end, ADOBE)
                            && u(bytes, end - 1) == 1, "Unsupported Adobe color transform");
                    adobe = true;
                    break;
                case 0xc4:
                case 0xdb:
                case 0xdd:
                case COMMENT:
                    break;
                default:
                    throw new IOException("Unknown or additional JPEG segment " + Integer.toHexString(marker));
            }
            parts.add(new Part(marker, at, end));
            at = end;
        }
        throw new IOException("JPEG scan missing");
    }

    private static void checkScan(byte[] bytes, int at) throws IOException {
        while (at < bytes.length - 1) {
            if (u(bytes, at++) != 255) continue;
            while (at < bytes.length && u(bytes, at) == 255) ++at;
            require(at < bytes.length, "Missing JPEG end");
            int marker = u(bytes, at++);
            if (marker == 0xd9) {
                require(at == bytes.length, "Multi-image or appended JPEG payload");
                return;
            }
            require(marker == 0 || (marker >= 0xd0 && marker <= 0xd7), "Unexpected marker inside baseline JPEG scan");
        }
        throw new IOException("Missing JPEG end");
    }

    byte[] replacePixels(byte[] encoded, byte[] rgbThumbnail, int thumbWidth, int thumbHeight) throws IOException {
        JpegEnvelope destination = inspect(encoded);
        require(destination.width == width && destination.height == height, "Encoded JPEG dimensions changed");
        ByteArrayOutputStream output = new ByteArrayOutputStream(encoded.length);
        output.write(255);
        output.write(0xd8);
        boolean wroteExif = false;
        boolean wroteJfif = false;
        for (Part part : parts) {
            if (part.marker == APP1) {
                writeExif(output, Arrays.copyOfRange(bytes, part.start + 4 + EXIF.length, part.end),
                        rgbThumbnail, thumbWidth, thumbHeight);
                wroteExif = true;
            } else if (part.metadata()) {
                part.write(output, bytes);
                if (part.marker == APP0) wroteJfif = true;
            }
        }
        if (!wroteJfif) {
            for (Part part : destination.parts) {
                if (part.marker == APP0) part.write(output, encoded);
            }
        }
        if (!wroteExif) writeExif(output, new byte[]{'I', 'I', 42, 0, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0},
                rgbThumbnail, thumbWidth, thumbHeight);
        for (Part part : destination.parts) {
            if (!part.metadata()) part.write(output, encoded);
        }
        return output.toByteArray();
    }

    private static void writeExif(ByteArrayOutputStream output, byte[] tiff, byte[] rgb,
                                  int width, int height) throws IOException {
        require(tiff.length >= 14, "Truncated EXIF TIFF");
        boolean little = tiff[0] == 'I' && tiff[1] == 'I';
        require(little || (tiff[0] == 'M' && tiff[1] == 'M'), "Invalid EXIF byte order");
        require(read16(tiff, 2, little) == 42, "Invalid EXIF signature");
        long rootOffset = read32(tiff, 4, little);
        require(rootOffset >= 8 && rootOffset <= tiff.length - 6, "Invalid primary EXIF directory");
        int root = (int) rootOffset;
        int count = read16(tiff, root, little);
        int next = root + 2 + 12 * count;
        require(next <= tiff.length - 4, "Truncated primary EXIF directory");

        int orientation = 1;
        for (int entry = root + 2; entry < next; entry += 12) {
            if (read16(tiff, entry, little) == 274) {
                require(read16(tiff, entry + 2, little) == 3 && read32(tiff, entry + 4, little) == 1,
                        "Invalid EXIF orientation entry");
                orientation = read16(tiff, entry + 8, little);
                require(orientation >= 1 && orientation <= 8, "Invalid EXIF orientation");
                break;
            }
        }

        final int directory = (tiff.length + 1) & ~1;
        final int entries = 11;
        final int bits = directory + 2 + entries * 12 + 4;
        final int strip = bits + 6;
        int length = 2 + EXIF.length + strip + rgb.length;
        require(length <= 65535 && rgb.length == width * height * 3, "EXIF has no room for new thumbnail");
        byte[] replacement = Arrays.copyOf(tiff, strip + rgb.length);
        put32(replacement, next, directory, little);
        put16(replacement, directory, entries, little);
        int entry = directory + 2;
        putEntry(replacement, entry, 256, 4, 1, width, little);
        putEntry(replacement, entry += 12, 257, 4, 1, height, little);
        putEntry(replacement, entry += 12, 258, 3, 3, bits, little);
        putEntry(replacement, entry += 12, 259, 3, 1, 1, little);
        putEntry(replacement, entry += 12, 262, 3, 1, 2, little);
        putEntry(replacement, entry += 12, 273, 4, 1, strip, little);
        putEntry(replacement, entry += 12, 274, 3, 1, orientation, little);
        putEntry(replacement, entry += 12, 277, 3, 1, 3, little);
        putEntry(replacement, entry += 12, 278, 4, 1, height, little);
        putEntry(replacement, entry += 12, 279, 4, 1, rgb.length, little);
        putEntry(replacement, entry + 12, 284, 3, 1, 1, little);
        for (int i = 0; i < 3; i++) put16(replacement, bits + i * 2, 8, little);
        System.arraycopy(rgb, 0, replacement, strip, rgb.length);

        output.write(255);
        output.write(APP1);
        output.write(length >>> 8);
        output.write(length);
        output.write(EXIF, 0, EXIF.length);
        output.write(replacement, 0, replacement.length);
    }

    private static void putEntry(byte[] bytes, int pos, int tag, int type, int count, int value, boolean little) {
        put16(bytes, pos, tag, little);
        put16(bytes, pos + 2, type, little);
        put32(bytes, pos + 4, count, little);
        if (type == 3 && count == 1) put16(bytes, pos + 8, value, little);
        else put32(bytes, pos + 8, value, little);
    }

    static boolean prefix(byte[] bytes, int start, int end, byte[] prefix) {
        if (end - start < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if (bytes[start + i] != prefix[i]) return false;
        return true;
    }

    private static int u(byte[] bytes, int at) { return bytes[at] & 255; }

    private static int be16(byte[] bytes, int at) { return (u(bytes, at) << 8) | u(bytes, at + 1); }

    private static int read16(byte[] bytes, int at, boolean little) {
        return little ? (u(bytes, at + 1) << 8) | u(bytes, at) : be16(bytes, at);
    }

    private static long read32(byte[] bytes, int at, boolean little) {
        int low = read16(bytes, little ? at : at + 2, little);
        int high = read16(bytes, little ? at + 2 : at, little);
        return ((long) high << 16) | low;
    }

    private static void put16(byte[] bytes, int at, int value, boolean little) {
        bytes[little ? at + 1 : at] = (byte) (value >>> 8);
        bytes[little ? at : at + 1] = (byte) value;
    }

    private static void put32(byte[] bytes, int at, int value, boolean little) {
        put16(bytes, little ? at : at + 2, value, little);
        put16(bytes, little ? at + 2 : at, value >>> 16, little);
    }

    private static void require(boolean condition, String problem) throws IOException {
        if (!condition) throw new IOException(problem);
    }
}
