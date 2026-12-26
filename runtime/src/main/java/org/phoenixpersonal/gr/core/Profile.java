package org.phoenixpersonal.gr.core;

import java.util.Map;

/** Immutable settings snapshot. Only the photo settings are applied in PE02. */
public final class Profile {
    public final boolean gr;
    public final boolean cinema;
    public final String lut;
    public final int lutPercent;
    public final boolean hdf;
    public final int hdfPercent;
    public final String preset;
    public final String videoLut;
    public final int videoLutPercent;

    public Profile(boolean gr, boolean cinema, String lut, int lutPercent, boolean hdf, int hdfPercent, String preset) {
        this(gr, cinema, lut, lutPercent, hdf, hdfPercent, preset, null, 100);
    }

    private Profile(boolean gr, boolean cinema, String lut, int lutPercent, boolean hdf, int hdfPercent,
                    String preset, String videoLut, int videoLutPercent) {
        this.gr = gr;
        this.cinema = cinema;
        this.lut = style(lut, false);
        this.lutPercent = percentage(lutPercent, "photo lut_percent");
        this.hdf = hdf;
        this.hdfPercent = percentage(hdfPercent, "hdf_percent");
        if (!"standard".equals(preset) && !"soft".equals(preset) && !"rich".equals(preset)) {
            throw new IllegalArgumentException("Unknown HDF preset");
        }
        this.preset = preset;
        this.videoLut = style(videoLut, false);
        this.videoLutPercent = percentage(videoLutPercent, "video lut_percent");
    }

    public static Profile defaults() {
        return new Profile(false, false, null, 100, false, 40, "standard");
    }

    public Profile withPhoto(boolean gr, boolean cinema, String lut, int lutPercent, boolean hdf,
                             int hdfPercent, String preset) {
        return new Profile(gr, cinema, lut, lutPercent, hdf, hdfPercent, preset, videoLut, videoLutPercent);
    }

    public String applicableLut() {
        if (!gr || lutPercent == 0 || lut == null) return null;
        return !cinema && lut.startsWith("gr4-cine-") ? null : lut;
    }

    public boolean appliesHdf() {
        return gr && hdf && hdfPercent != 0;
    }

    /** Throws on malformed or unsupported settings so callers can keep the last valid profile. */
    public static Profile parse(String input) {
        Map<String, Object> root = ProfileJson.read(input);
        int schema = field(root, "schema", Integer.class);
        if (schema != 1 && schema != 2) throw new IllegalArgumentException("Unsupported profile schema " + schema);
        String mode = field(root, "mode", String.class);
        if (!mode.equals("stock") && !mode.equals("gr")) throw new IllegalArgumentException("Unknown profile mode");
        Map<String, Object> photo = objectField(root, "photo");
        Map<String, Object> video = objectField(root, "video");
        return new Profile(mode.equals("gr"), schema == 2 && field(root, "cinema", Boolean.class),
            style(nullableLut(photo), schema == 1), field(photo, "lut_percent", Integer.class),
            field(photo, "hdf_enabled", Boolean.class), field(photo, "hdf_percent", Integer.class),
            field(photo, "hdf_preset", String.class),
            style(nullableLut(video), schema == 1), field(video, "lut_percent", Integer.class));
    }

    public String encode() {
        // Strings have been validated against fixed tokens and cannot contain JSON escape characters.
        return "{\"schema\":2,\"mode\":\"" + (gr ? "gr" : "stock") + "\",\"cinema\":" + cinema
            + ",\"photo\":{\"lut\":" + jsonLut(lut) + ",\"lut_percent\":" + lutPercent
            + ",\"hdf_enabled\":" + hdf + ",\"hdf_percent\":" + hdfPercent + ",\"hdf_preset\":\"" + preset
            + "\"},\"video\":{\"lut\":" + jsonLut(videoLut) + ",\"lut_percent\":" + videoLutPercent + "}}";
    }

    private static int percentage(int value, String name) {
        if (value < 0 || value > 100) throw new IllegalArgumentException(name + " must be between 0 and 100");
        return value;
    }

    private static String style(String value, boolean legacy) {
        if (value == null) return null;
        if (legacy) {
            switch (value) {
                case "GR3 Pos": return "gr3-pos";
                case "GR3 Neg": return "gr3-neg";
                case "GR4 Pos": return "gr4-pos";
                case "GR4 Neg": return "gr4-neg";
                case "GR4 Cine Y": return "gr4-cine-y";
                case "GR4 Cine G": return "gr4-cine-g";
                default: throw new IllegalArgumentException("Unknown schema 1 LUT");
            }
        }
        switch (value) {
            case "gr3-pos": case "gr3-neg": case "gr4-pos": case "gr4-neg":
            case "gr4-cine-y": case "gr4-cine-g": return value;
            default: throw new IllegalArgumentException("Unknown schema 2 LUT");
        }
    }

    private static String nullableLut(Map<String, Object> fields) {
        if (fields.containsKey("lut") && fields.get("lut") == null) return null;
        return field(fields, "lut", String.class);
    }

    private static String jsonLut(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private static <T> T field(Map<String, Object> fields, String name, Class<T> type) {
        Object value = fields.get(name);
        if (!type.isInstance(value)) throw new IllegalArgumentException("Missing or invalid profile field: " + name);
        return type.cast(value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> objectField(Map<String, Object> fields, String name) {
        return field(fields, name, Map.class);
    }
}
