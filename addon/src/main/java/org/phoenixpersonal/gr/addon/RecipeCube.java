package org.phoenixpersonal.gr.addon;

import java.io.IOException;
import java.io.Writer;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.color.LutCompiler;

/** Exports a display-sRGB look for the user's normal Phoenix Custom LUT import. */
public final class RecipeCube {
    private static final int GRID_MAX = 64; // The frozen converter accepts size 65, not 64.

    private RecipeCube() {}

    public static void write(ColorRecipe look, int[] baseArgb, Writer out) throws IOException {
        if ((look.baseLutId == null) != (baseArgb == null)) {
            throw new IllegalArgumentException("The recipe's base LUT must be resolved before export");
        }
        LutCompiler.Reference reference = new LutCompiler.Reference(look.params, baseArgb);
        out.write("# Phoenix Personal Edition PE03. Display-encoded sRGB.\n");
        out.write("# Apply native filter amount " + look.strengthPercent + "% once.\n");
        out.write("LUT_3D_SIZE 65\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\n");
        StringBuilder line = new StringBuilder(27);
        double[] rgb = new double[3];
        for (int b = 0; b <= GRID_MAX; b++) {
            for (int g = 0; g <= GRID_MAX; g++) {
                for (int r = 0; r <= GRID_MAX; r++) {
                    reference.apply(r / 64.0, g / 64.0, b / 64.0, rgb);
                    line.setLength(0);
                    fixed(line, rgb[0]).append(' ');
                    fixed(line, rgb[1]).append(' ');
                    fixed(line, rgb[2]).append('\n');
                    out.append(line);
                }
            }
        }
    }

    private static StringBuilder fixed(StringBuilder out, double value) {
        int code = (int) Math.round(value * 1_000_000);
        if (code == 1_000_000) return out.append("1.000000");
        out.append("0.");
        for (int power = 100_000; power > 0; power /= 10) out.append((char) ('0' + code / power % 10));
        return out;
    }
}
