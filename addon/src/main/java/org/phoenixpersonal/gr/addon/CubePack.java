package org.phoenixpersonal.gr.addon;

import org.phoenixpersonal.gr.nativecapture.CaptureStyle;

/** V2 source CUBEs and decoded RGB identity of their native 512x512 import output. */
public enum CubePack {
    GR3_POS("gr3-pos", "GR3 Pos", "83bbd1e80d173e2b80d13a5b604e2baec3f02c03e454b31b72b2dbb6b29addd9"),
    GR3_NEG("gr3-neg", "GR3 Neg", "3a0fb431ca9236615a8ac15f287f22d573835f26755c4f3de0b2311fe722db26"),
    GR4_POS("gr4-pos", "GR4 Pos", "95f23920e85ee4732227e4abcd4de16c497194f54a31e634969d5458a2ee7afb"),
    GR4_NEG("gr4-neg", "GR4 Neg", "14ff998fb2a2cd889f960ffa2461aa390d876ce7b6c203145516249dc0d98144"),
    CINE_Y("gr4-cine-y", "GR4 Cine Y", "186da5a1f7d39c2e7395e72c1344a79446172497af29541df8c83731b0df76d5"),
    CINE_G("gr4-cine-g", "GR4 Cine G", "7e535bcfbbad0e7acb0ebb783e690282404a318abe4097bcdf75ab78ef508d76");

    private final String id;
    private final String originalName;
    private final String rgbSha256;

    CubePack(String id, String originalName, String rgbSha256) {
        this.id = id;
        this.originalName = originalName;
        this.rgbSha256 = rgbSha256;
    }

    public CaptureStyle style() { return CaptureStyle.fromId(id); }
    public String originalName() { return originalName; }
    public String filename() { return originalName + ".cube"; }
    public String assetPath() { return "pe02r1/cube/" + filename(); }
    public String rgbSha256() { return rgbSha256; }

    public static CubePack forImportedName(String name) {
        if (name == null) return null;
        // SAF may append "(1)" on repeated exports. Pixel identity is still required.
        String basename = name.replaceFirst(" \\([0-9]+\\)$", "");
        for (CubePack cube : values()) {
            if (cube.originalName.equals(basename)) return cube;
        }
        return null;
    }
}
