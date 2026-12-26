package org.phoenixpersonal.gr.nativecapture;

import org.phoenixpersonal.gr.core.Profile;

/** Stable color IDs shared by the native photograph adapters and the PE02 Profile. */
public enum CaptureStyle {
    GR3_POS("gr3-pos", "GR3 Pos", 85),
    GR3_NEG("gr3-neg", "GR3 Neg", 90),
    GR4_POS("gr4-pos", "GR4 Pos", 85),
    GR4_NEG("gr4-neg", "GR4 Neg", 90),
    GR4_CINE_Y("gr4-cine-y", "Cinema Yellow", 75),
    GR4_CINE_G("gr4-cine-g", "Cinema Green", 75);

    private static final CaptureStyle[] STYLES = values();
    private static final int FIRST_NATIVE_ORDINAL = 475;
    private static final int NATIVE_CATEGORY = 10;

    private final String id;
    private final String label;
    private final int defaultPercent;
    private final String defaultValue;
    private final String token;

    CaptureStyle(String id, String label, int defaultPercent) {
        this.id = id;
        this.label = label;
        this.defaultPercent = defaultPercent;
        this.defaultValue = Integer.toString(profile(defaultPercent).lutPercent);
        this.token = "pe02r1_" + id.replace('-', '_');
    }

    public String id() { return id; }
    public String label() { return label; }
    public int defaultPercent() { return defaultPercent; }
    public boolean isCinema() { return id.startsWith("gr4-cine-"); }
    public String assetPath() { return "pe02/" + id + ".png"; }
    public String token() { return token; }
    public int ordinalValue() { return FIRST_NATIVE_ORDINAL + ordinal(); }
    public int effectId() { return (NATIVE_CATEGORY << 16) | ordinalValue(); }

    public Profile profile(int degree) {
        return Profile.defaults().withPhoto(true, isCinema(), id, degree, false, 40, "standard");
    }

    public static CaptureStyle fromProfile(Profile profile) {
        return fromId(profile.applicableLut());
    }

    public static CaptureStyle fromId(String id) {
        for (CaptureStyle style : STYLES) {
            if (style.id.equals(id)) return style;
        }
        return null;
    }

    public static CaptureStyle fromNativeId(int effectId) {
        if ((effectId >>> 16) != NATIVE_CATEGORY) return null;
        int offset = (effectId & 0xffff) - FIRST_NATIVE_ORDINAL;
        return offset >= 0 && offset < STYLES.length ? STYLES[offset] : null;
    }

    public static boolean isNativeOrdinal(int ordinal) {
        return ordinal >= FIRST_NATIVE_ORDINAL && ordinal < FIRST_NATIVE_ORDINAL + STYLES.length;
    }

    public static boolean isToken(String token) {
        for (CaptureStyle style : STYLES) {
            if (style.token.equals(token)) return true;
        }
        return false;
    }

    /** Null delegates to the vendor's existing default. */
    public static String defaultForNativeId(int effectId) {
        CaptureStyle style = fromNativeId(effectId);
        return style == null ? null : style.defaultValue;
    }

    /** Packed native capture values, taken together inside EffectController's writer lock. */
    public static long snapshot(int effectId, int degree, int originalId) {
        if (degree == 0 && fromNativeId(effectId) != null) effectId = originalId;
        return ((long) effectId << 32) | (degree & 0xffffffffL);
    }

    public static boolean isNativeSelection(String value) {
        if (value == null || value.length() != 6) return false;
        int effectId = 0;
        for (int i = 0; i < value.length(); i++) {
            int digit = value.charAt(i) - '0';
            if (digit < 0 || digit > 9) return false;
            effectId = effectId * 10 + digit;
        }
        return fromNativeId(effectId) != null;
    }
}
