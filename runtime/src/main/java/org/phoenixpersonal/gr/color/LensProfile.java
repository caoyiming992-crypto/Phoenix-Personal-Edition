package org.phoenixpersonal.gr.color;

/** Known hardware roles on aurora. Product lens descriptors are separate from Camera2 physical IDs. */
public enum LensProfile {
    MAIN("aurora-main", "Main", "LYT-900", 23, 0, null),
    ULTRAWIDE("aurora-ultrawide", "Ultra-wide", "IMX858", 12, 21, null),
    FLOATING_TELE("aurora-floating-tele", "Floating telephoto", "IMX858", 75, 20, null),
    PERISCOPE_TELE("aurora-periscope-tele", "Periscope telephoto", "IMX858", 120, 23, null),
    UNKNOWN(null, "Unknown", null, 0, -1, null);

    private static final LensProfile[] PROFILES = values();

    public final String id;
    public final String hardwareRole;
    public final String sensorModel;
    public final int equivalentFocalLengthMm;
    public final int vendorRoleId;
    public final String physicalCameraId;
    public final ColorParams correction;

    LensProfile(String id, String hardwareRole, String sensorModel, int equivalentFocalLengthMm, int vendorRoleId,
                String physicalCameraId) {
        this.id = id;
        this.hardwareRole = hardwareRole;
        this.sensorModel = sensorModel;
        this.equivalentFocalLengthMm = equivalentFocalLengthMm;
        this.vendorRoleId = vendorRoleId;
        this.physicalCameraId = physicalCameraId;
        this.correction = ColorParams.neutral();
    }

    public static LensProfile fromId(String id) {
        if (id != null) {
            for (LensProfile profile : PROFILES) {
                if (id.equals(profile.id)) return profile;
            }
        }
        return UNKNOWN;
    }

    /** Route only a vendor role established by the camera's role adapter on a confirmed aurora host. */
    public static LensProfile forVendorRole(String deviceCodename, int roleId) {
        if ("aurora".equals(deviceCodename) && roleId >= 0) {
            for (LensProfile profile : PROFILES) {
                if (roleId == profile.vendorRoleId) return profile;
            }
        }
        return UNKNOWN;
    }

    /** Use only a physical ID from a verified aurora hardware mapping. */
    public static LensProfile forPhysicalId(String physicalId) {
        if (physicalId != null) {
            for (LensProfile profile : PROFILES) {
                if (physicalId.equals(profile.physicalCameraId)) return profile;
            }
        }
        return UNKNOWN;
    }

    public boolean isNeutral() {
        return correction.isNeutral();
    }
}
