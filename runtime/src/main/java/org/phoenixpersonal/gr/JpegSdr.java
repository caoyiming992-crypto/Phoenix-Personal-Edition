package org.phoenixpersonal.gr;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Narrow container contract for the independently rendered SDR JPEG path. */
final class JpegSdr {
    private static final int SOI = 0xd8;
    private static final int EOI = 0xd9;
    private static final int SOS = 0xda;
    private static final int APP1 = 0xe1;
    private static final int APP2 = 0xe2;
    private static final int MAX_ICC_PACKETS = 16;

    static final class Unsupported extends IOException {
        Unsupported() { super("Unsupported JPEG container or color metadata"); }
    }

    static final class Metadata {
        int width;
        int height;
        byte[] exif;
        byte[][] icc;
        int exifColor = -1;

        boolean hasIcc() { return icc != null; }
    }

    static Metadata inspect(InputStream input) throws IOException {
        DataInputStream source = new DataInputStream(new BufferedInputStream(input));
        try {
            if (source.readUnsignedShort() != (0xff00 | SOI)) throw new Unsupported();
            Metadata result = new Metadata();
            boolean inScan = false;
            boolean hasScan = false;
            for (;;) {
                int marker = nextMarker(source, inScan);
                inScan = false;
                if (marker == EOI) {
                    if (!hasScan || result.width == 0 || source.read() != -1) throw new Unsupported();
                    if (result.hasIcc()) {
                        inspectIcc(result.icc);
                    } else if (result.exifColor != -1 && result.exifColor != 1) {
                        throw new Unsupported();
                    }
                    return result;
                }
                int length = source.readUnsignedShort() - 2;
                if (length < 0) throw new Unsupported();
                byte[] bytes = new byte[length];
                source.readFully(bytes);
                switch (marker) {
                    case 0xc0: // Baseline DCT
                    case 0xc1: // Extended sequential 8-bit DCT
                    case 0xc2: // Progressive DCT
                        if (result.width != 0 || length != 15 || u8(bytes, 0) != 8 || u8(bytes, 5) != 3) {
                            throw new Unsupported();
                        }
                        result.height = (u8(bytes, 1) << 8) | u8(bytes, 2);
                        result.width = (u8(bytes, 3) << 8) | u8(bytes, 4);
                        if (result.height == 0 || result.width == 0) throw new Unsupported();
                        break;
                    case SOS:
                        if (result.width == 0 || length < 6) throw new Unsupported();
                        hasScan = true;
                        inScan = true;
                        break;
                    case APP1:
                        if (hasScan || result.exif != null || !startsWith(bytes, "Exif\0\0")) {
                            throw new Unsupported();
                        }
                        result.exif = bytes;
                        inspectExif(result);
                        break;
                    case APP2:
                        if (hasScan || !startsWith(bytes, "ICC_PROFILE\0") || length < 15) throw new Unsupported();
                        int sequence = u8(bytes, 12);
                        int total = u8(bytes, 13);
                        if (total < 1 || total > MAX_ICC_PACKETS || sequence < 1 || sequence > total) {
                            throw new Unsupported();
                        }
                        if (result.icc == null) result.icc = new byte[total][];
                        if (result.icc.length != total || result.icc[sequence - 1] != null) throw new Unsupported();
                        result.icc[sequence - 1] = bytes;
                        break;
                    case 0xe0:
                        if (!startsWith(bytes, "JFIF\0") && !startsWith(bytes, "JFXX\0")) throw new Unsupported();
                        break;
                    case 0xee:
                        if (length != 12 || !startsWith(bytes, "Adobe") || u8(bytes, 11) > 1) throw new Unsupported();
                        break;
                    case 0xc4: // DHT
                    case 0xdb: // DQT
                    case 0xdd: // DRI
                    case 0xfe: // Comments are not propagated to the rendered output.
                        break;
                    default:
                        throw new Unsupported();
                }
            }
        } catch (EOFException malformed) {
            throw new Unsupported();
        }
    }

    private static void inspectExif(Metadata meta) throws Unsupported {
        byte[] bytes = meta.exif;
        if (bytes.length < 14) throw new Unsupported();
        boolean little = bytes[6] == 'I' && bytes[7] == 'I';
        if (!little && !(bytes[6] == 'M' && bytes[7] == 'M')) throw new Unsupported();
        if (read16(bytes, 8, little) != 42) throw new Unsupported();
        int ifd = tiffOffset(bytes, 10, little);
        int entries = ifdEntries(bytes, ifd, little);
        int subIfd = -1;
        boolean orientationSeen = false;
        for (int offset = ifd + 2; offset < ifd + 2 + 12 * entries; offset += 12) {
            int tag = read16(bytes, offset, little);
            if (tag == 0x0112) {
                int orientation = shortValue(bytes, offset, little);
                if (orientationSeen || orientation < 1 || orientation > 8) throw new Unsupported();
                orientationSeen = true;
            } else if (tag == 0x8769) {
                if (subIfd != -1 || read16(bytes, offset + 2, little) != 4
                        || read32(bytes, offset + 4, little) != 1) throw new Unsupported();
                subIfd = tiffOffset(bytes, offset + 8, little);
            } else if (tag == 0x014a || tag == 0x02bc || tag == 0x8773) {
                // Alternate image IFDs, TIFF XMP and a second form of ICC are outside this contract.
                throw new Unsupported();
            }
        }
        if (subIfd != -1) {
            int count = ifdEntries(bytes, subIfd, little);
            for (int offset = subIfd + 2; offset < subIfd + 2 + 12 * count; offset += 12) {
                if (read16(bytes, offset, little) != 0xa001) continue;
                if (meta.exifColor != -1) throw new Unsupported();
                meta.exifColor = shortValue(bytes, offset, little);
                if (meta.exifColor != 1 && meta.exifColor != 0xffff) throw new Unsupported();
            }
        }
        // Keep the original orientation and primary TIFF offsets. Unlink the old miniature.
        int nextIfdPointer = ifd + 2 + 12 * entries;
        Arrays.fill(bytes, nextIfdPointer, nextIfdPointer + 4, (byte) 0);
    }

    private static int ifdEntries(byte[] bytes, int start, boolean little) throws Unsupported {
        int count = read16(bytes, start, little);
        if (start + 2 + 12 * count + 4 > bytes.length) throw new Unsupported();
        return count;
    }

    private static int shortValue(byte[] bytes, int entry, boolean little) throws Unsupported {
        if (read16(bytes, entry + 2, little) != 3 || read32(bytes, entry + 4, little) != 1) {
            throw new Unsupported();
        }
        return read16(bytes, entry + 8, little);
    }

    private static int tiffOffset(byte[] bytes, int field, boolean little) throws Unsupported {
        long offset = read32(bytes, field, little);
        if (offset < 8 || offset > bytes.length - 12) throw new Unsupported();
        return (int) offset + 6;
    }

    private static void inspectIcc(byte[][] packets) throws Unsupported {
        int length = 0;
        for (byte[] packet : packets) {
            if (packet == null) throw new Unsupported();
            length += packet.length - 14;
        }
        byte[] bytes = new byte[length];
        int at = 0;
        for (byte[] packet : packets) {
            System.arraycopy(packet, 14, bytes, at, packet.length - 14);
            at += packet.length - 14;
        }
        if (length < 132 || read32(bytes, 0, false) != length || code(bytes, 16) != 0x52474220  // RGB
                || code(bytes, 20) != 0x58595a20 || code(bytes, 36) != 0x61637370) {            // XYZ, acsp
            throw new Unsupported();
        }
        // Matrix/TRC sRGB in D50 PCS only. Do not trust a decoder fallback's reported sRGB.
        double[][] srgb = {{0.4361, 0.2225, 0.0139}, {0.3851, 0.7169, 0.0971}, {0.1431, 0.0606, 0.7142}};
        int[] channels = {'r', 'g', 'b'};
        for (int i = 0; i < channels.length; i++) {
            int channel = channels[i] << 24;
            int[] xyz = iccTag(bytes, channel | 0x0058595a);
            if (xyz[1] < 20 || code(bytes, xyz[0]) != 0x58595a20) throw new Unsupported();
            for (int axis = 0; axis < 3; axis++) {
                if (Math.abs(s15fixed16(bytes, xyz[0] + 8 + 4 * axis) - srgb[i][axis]) > 0.009) throw new Unsupported();
            }
            int[] trc = iccTag(bytes, channel | 0x00545243);
            for (int sample = 0; sample <= 64; sample++) {
                double x = sample / 64.0;
                double expected = x <= 0.04045 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4);
                if (!(Math.abs(iccCurve(bytes, trc[0], trc[1], x) - expected) <= 0.004)) throw new Unsupported();
            }
        }
    }

    private static int[] iccTag(byte[] bytes, int wanted) throws Unsupported {
        long count = read32(bytes, 128, false);
        if (count > 256 || 132 + count * 12 > bytes.length) throw new Unsupported();
        int[] result = null;
        for (int row = 132; row < 132 + count * 12; row += 12) {
            int signature = code(bytes, row);
            if (signature == 0x41324230 || signature == 0x41324231 || signature == 0x41324232
                    || signature == 0x44324230 || signature == 0x44324231 || signature == 0x44324232
                    || signature == 0x44324233) throw new Unsupported(); // Alternate A2B/D2B transforms.
            long offset = read32(bytes, row + 4, false);
            long size = read32(bytes, row + 8, false);
            if (offset < 132 + count * 12 || size < 8 || offset + size > bytes.length) throw new Unsupported();
            if (signature == wanted) {
                if (result != null) throw new Unsupported();
                result = new int[] {(int) offset, (int) size};
            }
        }
        if (result == null) throw new Unsupported();
        return result;
    }

    private static double iccCurve(byte[] bytes, int offset, int size, double x) throws Unsupported {
        if (size < 12) throw new Unsupported();
        int type = code(bytes, offset);
        if (type == 0x63757276) { // curv: sampled transfer table
            long count = read32(bytes, offset + 8, false);
            if (count < 2 || 12 + 2 * count > size) throw new Unsupported();
            double u = x * (count - 1);
            int low = Math.min((int) u, (int) count - 2);
            double left = read16(bytes, offset + 12 + 2 * low, false);
            double right = read16(bytes, offset + 14 + 2 * low, false);
            return (left + (right - left) * (u - low)) / 65535.0;
        }
        if (type == 0x70617261) { // para: standard sRGB forms 3 and 4
            int format = read16(bytes, offset + 8, false);
            if ((format != 3 && format != 4) || size < (format == 3 ? 32 : 40)) throw new Unsupported();
            double g = s15fixed16(bytes, offset + 12);
            double a = s15fixed16(bytes, offset + 16);
            double b = s15fixed16(bytes, offset + 20);
            double c = s15fixed16(bytes, offset + 24);
            double d = s15fixed16(bytes, offset + 28);
            double e = format == 4 ? s15fixed16(bytes, offset + 32) : 0;
            double f = format == 4 ? s15fixed16(bytes, offset + 36) : 0;
            return x >= d ? Math.pow(a * x + b, g) + e : c * x + f;
        }
        throw new Unsupported();
    }

    private static int code(byte[] bytes, int offset) { return (int) read32(bytes, offset, false); }
    private static double s15fixed16(byte[] bytes, int offset) { return code(bytes, offset) / 65536.0; }

    private static int read16(byte[] bytes, int at, boolean little) {
        return (u8(bytes, at + (little ? 1 : 0)) << 8) | u8(bytes, at + (little ? 0 : 1));
    }

    private static long read32(byte[] bytes, int at, boolean little) {
        long high = read16(bytes, at + (little ? 2 : 0), little);
        return (high << 16) | read16(bytes, at + (little ? 0 : 2), little);
    }

    private static int nextMarker(DataInputStream source, boolean inScan) throws IOException {
        for (;;) {
            int prefix = source.readUnsignedByte();
            if (prefix != 0xff) {
                if (!inScan) throw new Unsupported();
                continue;
            }
            int marker;
            do {
                marker = source.readUnsignedByte();
            } while (marker == 0xff);
            if (inScan && (marker == 0 || (marker >= 0xd0 && marker <= 0xd7))) continue;
            if (marker < 0xc0 || marker == SOI || (marker >= 0xd0 && marker <= 0xd7)) {
                throw new Unsupported();
            }
            return marker;
        }
    }

    private static int u8(byte[] bytes, int at) { return bytes[at] & 0xff; }

    private static boolean startsWith(byte[] bytes, String prefix) {
        byte[] expected = prefix.getBytes(StandardCharsets.US_ASCII);
        if (expected.length > bytes.length) return false;
        for (int at = 0; at < expected.length; at++) if (bytes[at] != expected[at]) return false;
        return true;
    }

    static void writeWithMetadata(InputStream encoded, OutputStream out, Metadata meta) throws IOException {
        DataInputStream input = new DataInputStream(new BufferedInputStream(encoded));
        if (input.read() != 0xff || input.read() != SOI) throw new Unsupported();
        out.write(0xff);
        out.write(SOI);
        // Retain the encoder's leading JFIF marker at the start of the new file, if supplied.
        input.mark(2);
        if (input.read() == 0xff && input.read() == 0xe0) {
            int size = input.readUnsignedShort() - 2;
            if (size < 0) throw new Unsupported();
            byte[] app0 = new byte[size];
            input.readFully(app0);
            writeSegment(out, 0xe0, app0);
        } else {
            input.reset();
        }
        if (meta.exif != null) writeSegment(out, APP1, meta.exif);
        if (meta.icc != null) for (byte[] packet : meta.icc) writeSegment(out, APP2, packet);
        copy(input, out, Long.MAX_VALUE);
    }

    static void copy(InputStream in, OutputStream out, long limit) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long copied = 0;
        for (int count; (count = in.read(buffer)) != -1;) {
            copied += count;
            if (copied > limit) throw new IOException("File exceeds the supported byte limit");
            out.write(buffer, 0, count);
        }
    }

    private static void writeSegment(OutputStream out, int marker, byte[] payload) throws IOException {
        int length = payload.length + 2;
        out.write(0xff);
        out.write(marker);
        out.write(length >> 8);
        out.write(length & 0xff);
        out.write(payload);
    }
}
