import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;
import org.phoenixpersonal.gr.core.Lut;
import org.phoenixpersonal.gr.core.Profile;

public final class CoreTest {
    private static final String V1 = "{\"schema\":1,\"mode\":\"gr\",\"photo\":{\"lut\":\"GR4 Cine Y\","
        + "\"lut_percent\":75,\"hdf_enabled\":true,\"hdf_percent\":40,\"hdf_preset\":\"standard\"},"
        + "\"video\":{\"lut\":\"GR3 Neg\",\"lut_percent\":29}}";

    private static final String[] IDS = {"gr3-pos", "gr3-neg", "gr4-pos", "gr4-neg", "gr4-cine-y", "gr4-cine-g"};

    public static void main(String[] args) throws Exception {
        Profile defaults = Profile.defaults();
        check(!defaults.gr && !defaults.cinema && defaults.lut == null && !defaults.hdf
            && defaults.hdfPercent == 40 && defaults.applicableLut() == null && !defaults.appliesHdf(), "stock defaults");
        Profile v1 = Profile.parse(V1);
        check(v1.gr && v1.hdf && v1.appliesHdf() && "standard".equals(v1.preset), "v1 hdf");
        check("gr4-cine-y".equals(v1.lut) && v1.lutPercent == 75 && v1.applicableLut() == null, "v1 cine opt-in");
        Profile unlocked = v1.withPhoto(true, true, v1.lut, v1.lutPercent, true, 0, "soft");
        check("gr4-cine-y".equals(unlocked.applicableLut()) && !unlocked.appliesHdf(), "cine opt-in and hdf zero");
        check(v1.applicableLut() == null && v1.appliesHdf(), "session profile stays unchanged after a save");
        Profile roundTrip = Profile.parse(unlocked.encode());
        check(roundTrip.encode().equals(unlocked.encode()) && "gr3-neg".equals(roundTrip.videoLut)
            && roundTrip.videoLutPercent == 29 && roundTrip.encode().contains("\"schema\":2"), "v2 round trip preserves video");
        Profile stock = unlocked.withPhoto(false, true, "gr3-pos", 100, true, 40, "rich");
        check(stock.applicableLut() == null && !stock.appliesHdf(), "stock bypass");
        Profile noLut = unlocked.withPhoto(true, true, "gr3-pos", 0, false, 40, "standard");
        check(noLut.applicableLut() == null && !noLut.appliesHdf(), "zero LUT and off HDF bypass");
        rejected(V1.replace("\"schema\":1", "\"schema\":3"));
        rejected(V1.replace("GR4 Cine Y", "Unknown"));
        rejected(V1.replace("\"lut_percent\":75", "\"lut_percent\":101"));
        rejected(V1.replace("\"lut_percent\":75", "\"lut_percent\":75.0"));
        rejected(V1.replace("\"lut_percent\":75", "\"lut_percent\":075"));
        rejected(V1.replace("\"hdf_enabled\":true", "\"hdf_enabled\":\"true\""));
        rejected(V1.replace("\"mode\":\"gr\"", "\"mode\":\"gr\",\"mode\":\"stock\""));
        rejected(V1.replace("\"mode\":\"gr\"", "\"mode\":\"gr\",\"extra\":[,]"));
        rejected(V1.substring(0, V1.length() - 1));
        rejected(V1 + "{}");
        check("gr4-cine-y".equals(Profile.parse(V1.replace("GR4 Cine Y", "GR4 Cine \\u0059")).lut), "JSON escape");
        System.out.println("PASS stock, v1 -> v2, snapshots, cine opt-in, video preservation and malformed profile rejection");

        int[] pixels = {0x47123456, 0x00000000, 0xffffffff, 0x7f64c832, 0x85808080, 0xff030406};
        int[] original = pixels.clone();
        Lut.apply(pixels, null, 0);
        check(Arrays.equals(original, pixels), "0% bit exact with no atlas");
        Lut.apply(pixels, atlas(false), 100);
        check(Arrays.equals(original, pixels), "identity and input alpha");
        int[] axis = atlas(true);
        Lut.apply(pixels, axis, 50);
        check(Arrays.equals(pixels, new int[] {0x47342345, 0, 0xffffffff, 0x7f4b967d, 0x85808080, 0xff040305}), "50% axes");
        pixels = original.clone();
        Lut.apply(pixels, axis, 100);
        check(Arrays.equals(pixels, new int[] {0x47561234, 0, 0xffffffff, 0x7f3264c8, 0x85808080, 0xff060304}), "100% axes");
        try {
            Lut.apply(pixels, new int[16], 100);
            throw new AssertionError("wrong atlas size accepted");
        } catch (IllegalArgumentException expected) { }
        check(pixels[0] == 0x47561234, "invalid atlas left input untouched");
        System.out.println("PASS 0/50/100%, identity, asymmetrical axes, gray, edge, alpha and invalid atlas");

        int[] results = new int[IDS.length];
        for (int style = 0; style < IDS.length; style++) {
            BufferedImage image = ImageIO.read(Path.of(args[0], IDS[style] + ".png").toFile());
            check(image.getWidth() == 512 && image.getHeight() == 512, "real asset dimension");
            int[] atlas = image.getRGB(0, 0, 512, 512, null, 0, 512);
            for (int color : atlas) check((color >>> 24) == 255, "real atlas alpha");
            int[] test = new int[4096 + 256];
            for (int gray = 0; gray < 256; gray++) test[gray] = 0x93000000 | gray * 0x10101;
            java.util.Random random = new java.util.Random(130);
            for (int i = 256; i < test.length; i++) test[i] = random.nextInt();
            int[] real = test.clone();
            Lut.apply(real, atlas, 100);
            int[] half = test.clone();
            Lut.apply(half, atlas, 50);
            int maxError = 0;
            for (int i = 0; i < test.length; i++) {
                maxError = Math.max(maxError, channelsError(real[i], reference(test[i], atlas, 1.0)));
                maxError = Math.max(maxError, channelsError(half[i], reference(test[i], atlas, 0.5)));
            }
            check(maxError == 0, "independent float64 runtime sample: " + IDS[style] + " error=" + maxError);
            results[style] = Arrays.hashCode(real);
            check(results[style] != Arrays.hashCode(test), "real look has an effect");
            System.out.println("PASS " + IDS[style] + " 4352 samples at 50/100%, max RGB8 discrepancy " + maxError
                + ", output hash " + Integer.toUnsignedString(results[style], 16));
        }
        check(Arrays.stream(results).distinct().count() == IDS.length, "six unique style effects");
    }

    private static int[] atlas(boolean permuted) {
        int[] atlas = new int[512 * 512];
        for (int b = 0; b < 64; b++) {
            for (int g = 0; g < 64; g++) {
                for (int r = 0; r < 64; r++) {
                    int ri = (int) Math.round(r * 255.0 / 63);
                    int gi = (int) Math.round(g * 255.0 / 63);
                    int bi = (int) Math.round(b * 255.0 / 63);
                    atlas[index(r, g, b)] = 0xff000000 | (permuted ? bi << 16 | ri << 8 | gi : ri << 16 | gi << 8 | bi);
                }
            }
        }
        return atlas;
    }

    private static int index(int r, int g, int b) {
        int x = (b % 8) * 64 + r;
        int y = (b / 8) * 64 + g;
        return y * 512 + x;
    }

    private static int reference(int color, int[] atlas, double strength) {
        double[] coordinates = {((color >>> 16) & 255) / 255.0 * 63,
            ((color >>> 8) & 255) / 255.0 * 63, (color & 255) / 255.0 * 63};
        int result = color & 0xff000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            double weighted = 0;
            for (int corner = 0; corner < 8; corner++) {
                double weight = 1;
                int[] at = new int[3];
                for (int axis = 0; axis < 3; axis++) {
                    double coordinate = coordinates[axis];
                    int low = (int) coordinate;
                    boolean upper = (corner & (1 << axis)) != 0;
                    at[axis] = Math.min(63, low + (upper ? 1 : 0));
                    weight *= upper ? coordinate - low : 1 - (coordinate - low);
                }
                weighted += weight * ((atlas[index(at[0], at[1], at[2])] >>> shift) & 255);
            }
            result |= (int) Math.round(((color >>> shift) & 255) * (1 - strength) + weighted * strength + 1e-10) << shift;
        }
        return result;
    }

    private static int channelsError(int a, int b) {
        int error = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            error = Math.max(error, Math.abs(((a >>> shift) & 255) - ((b >>> shift) & 255)));
        }
        return error;
    }

    private static void rejected(String value) {
        try {
            Profile.parse(value);
            throw new AssertionError("invalid profile accepted: " + value);
        } catch (IllegalArgumentException expected) { }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
