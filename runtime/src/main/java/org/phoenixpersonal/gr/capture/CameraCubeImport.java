package org.phoenixpersonal.gr.capture;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;

/** Converts a selected display-sRGB CUBE using the camera's fixed Phoenix parser and sampler. */
public final class CameraCubeImport {
    private static final String STORE = "com.prometheus.camera.filters.CustomLutStore";
    private static final int SIZE = 512;
    private static final int MAX_INPUT = 16 * 1024 * 1024;
    private static final int MAX_LINE = 64 * 1024;

    private CameraCubeImport() {}

    public static byte[] toPng(ClassLoader cameraLoader, InputStream input) throws IOException {
        if (cameraLoader == null || input == null) throw new IOException("CUBE 输入或相机加载器缺失");
        try {
            Class<?> store = Class.forName(STORE, false, cameraLoader);
            Method parse = store.getDeclaredMethod("parse", InputStream.class);
            Method render = store.getDeclaredMethod("render", parse.getReturnType());
            if (store.getClassLoader() != cameraLoader || !parse.getReturnType().getName().equals(STORE + "$Cube")
                    || render.getReturnType() != int[].class || !Modifier.isStatic(parse.getModifiers())
                    || !Modifier.isStatic(render.getModifiers())) throw new IOException("相机 CUBE 方法签名不符");
            parse.setAccessible(true);
            render.setAccessible(true);
            Object cube = parse.invoke(null, new BoundedCubeInput(input));
            int[] pixels = (int[]) render.invoke(null, cube);
            if (pixels == null || pixels.length != SIZE * SIZE) throw new IOException("CUBE 图集尺寸不符");
            return png(pixels);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            if (cause instanceof Error && !(cause instanceof LinkageError)) throw (Error) cause;
            throw new IOException("CUBE 转换失败：" + cause.getMessage(), cause);
        } catch (ReflectiveOperationException | SecurityException | LinkageError error) {
            throw new IOException("当前相机缺少受支持的 CUBE 解析或渲染方法", error);
        }
    }

    /** Bound the provider before the upstream BufferedReader allocates a complete line. */
    private static final class BoundedCubeInput extends FilterInputStream {
        private int bytes, line;
        private boolean firstToken = true, domainLine;
        private final ByteArrayOutputStream directive = new ByteArrayOutputStream(64);

        BoundedCubeInput(InputStream input) { super(input); }

        private void count(int value) throws IOException {
            if (++bytes > MAX_INPUT) throw new IOException("CUBE 超过 16 MiB");
            if (value == '\n' || value == '\r') {
                finishLine();
                return;
            }
            if (++line > MAX_LINE) throw new IOException("CUBE 单行超过 64 KiB");
            if (firstToken && value > ' ') {
                firstToken = false;
                domainLine = value == 'D' || value == 'd';
            }
            if (domainLine) directive.write(value);
        }

        private void finishLine() throws IOException {
            if (domainLine) {
                String[] fields = directive.toString("UTF-8").trim().split("\\s+", 5);
                boolean min = fields[0].equalsIgnoreCase("DOMAIN_MIN");
                if (min || fields[0].equalsIgnoreCase("DOMAIN_MAX")) {
                    if (fields.length != 4) throw new IOException("CUBE DOMAIN 需要三个通道");
                    for (int i=1; i<4; i++) {
                        float value;
                        try { value = Float.parseFloat(fields[i]); }
                        catch (NumberFormatException e) { throw new IOException("CUBE DOMAIN 无效", e); }
                        // The frozen comparison alone lets a NaN bound pass.
                        if (!Float.isFinite(value) || Math.abs(value - (min ? 0f : 1f)) > 1e-6f)
                            throw new IOException("CUBE DOMAIN 必须为有限的 0–1 范围");
                    }
                }
                directive.reset();
            }
            line = 0;
            firstToken = true;
            domainLine = false;
        }

        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0) count(value); else finishLine();
            return value;
        }

        @Override public int read(byte[] data, int start, int length) throws IOException {
            int read = in.read(data, start, Math.min(length, MAX_INPUT - bytes + 1));
            for (int i = 0; i < read; i++) count(data[start + i] & 255);
            if (read < 0) finishLine();
            return read;
        }
    }

    private static byte[] png(int[] pixels) throws IOException {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        byte[] row = new byte[1 + SIZE * 3]; // PNG filter 0 followed by RGB samples.
        try (DeflaterOutputStream deflate = new DeflaterOutputStream(compressed)) {
            for (int y = 0; y < SIZE; y++) {
                int offset = 1;
                for (int x = 0; x < SIZE; x++) {
                    int pixel = pixels[y * SIZE + x];
                    row[offset++] = (byte)(pixel >> 16);
                    row[offset++] = (byte)(pixel >> 8);
                    row[offset++] = (byte)pixel;
                }
                deflate.write(row);
            }
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeLong(0x89504e470d0a1a0aL);
        chunk(out, "IHDR", ByteBuffer.allocate(13).putInt(SIZE).putInt(SIZE)
                .put((byte)8).put((byte)2).array());
        chunk(out, "sRGB", new byte[] {0});
        chunk(out, "IDAT", compressed.toByteArray());
        chunk(out, "IEND", new byte[0]);
        return bytes.toByteArray();
    }

    private static void chunk(DataOutputStream out, String name, byte[] data) throws IOException {
        byte[] type = name.getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(type);
        crc.update(data);
        out.writeInt(data.length);
        out.write(type);
        out.write(data);
        out.writeInt((int)crc.getValue());
    }
}
