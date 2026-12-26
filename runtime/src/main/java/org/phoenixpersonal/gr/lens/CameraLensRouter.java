package org.phoenixpersonal.gr.lens;

import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureResult;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Objects;
import java.util.WeakHashMap;
import org.phoenixpersonal.gr.color.LensProfile;

/** Reads the frozen Xiaomi camera's own result and role registry without opening a camera. */
public final class CameraLensRouter {
    private final Class<?> moduleType;
    private final boolean aurora;
    private final Method cameraManager;
    private final Method cameraProxy;
    private final Method captureSession;
    private final Method cameraCapabilities;
    private final Field characteristics;
    private final Field openedCameraId;
    private final Method roleRegistry;
    private final Method lookupRole;
    private final Method vendorResult;
    private final Object vendorPhysicalTag;
    private final Object vendorMasterTag;
    private final CaptureResult.Key<Integer> vendorPhysicalKey;
    private final CaptureResult.Key<Integer> vendorMasterKey;

    // Camera2 sessions use object identity. The values do not retain their session keys.
    private final WeakHashMap<CameraCaptureSession, SessionResults> results = new WeakHashMap<>();

    private CameraLensRouter(ClassLoader loader, Class<?> moduleType, String deviceCodename)
            throws ReflectiveOperationException {
        this.moduleType = moduleType;
        aurora = "aurora".equals(deviceCodename);
        cameraManager = moduleType.getMethod("getCameraManager");
        cameraProxy = cameraManager.getReturnType().getMethod("V");
        Class<?> proxyType = cameraProxy.getReturnType();
        captureSession = proxyType.getMethod("r");
        cameraCapabilities = proxyType.getMethod("q");
        characteristics = cameraCapabilities.getReturnType().getField("d");
        openedCameraId = proxyType.getField("a");

        Class<?> container = Class.forName("u6.f", false, loader);
        roleRegistry = container.getMethod("T");
        lookupRole = container.getMethod("Q", int.class);
        Class<?> tagType = Class.forName("ga.D0", false, loader);
        Class<?> tags = Class.forName("ga.C0", false, loader);
        vendorPhysicalTag = tags.getField("C0").get(null);
        vendorMasterTag = tags.getField("B0").get(null);
        Method tagName = tagType.getMethod("b");
        if (!"xiaomi.smoothTransition.physicalCameraId".equals(tagName.invoke(vendorPhysicalTag))
                || !"xiaomi.smoothTransition.masterCameraId".equals(tagName.invoke(vendorMasterTag))) {
            throw new NoSuchFieldException("Frozen Xiaomi SAT result tags changed");
        }
        vendorResult = Class.forName("ga.E0", false, loader).getMethod("l",
                CaptureResult.class, tagType, int.class);
        Method tagKey = tagType.getMethod("a");
        vendorPhysicalKey = aurora ? resultKey(tagKey, vendorPhysicalTag) : null;
        vendorMasterKey = aurora ? resultKey(tagKey, vendorMasterTag) : null;
    }

    public static CameraLensRouter bind(ClassLoader loader, Class<?> moduleType, String deviceCodename)
            throws ReflectiveOperationException {
        return new CameraLensRouter(loader, moduleType, deviceCodename);
    }

    @SuppressWarnings("unchecked")
    private static CaptureResult.Key<Integer> resultKey(Method extractor, Object tag)
            throws ReflectiveOperationException {
        return (CaptureResult.Key<Integer>) extractor.invoke(tag);
    }

    /** Reports first or changed optical evidence. The reader selects the actual current session. */
    public synchronized boolean observe(CameraCaptureSession session, CaptureResult result) {
        if (session == null || result == null) return false;
        SessionResults current = results.get(session);
        if (current != null) {
            return current.update(result) && current.opticsChanged(vendorPhysicalKey, vendorMasterKey);
        }
        SessionResults first = new SessionResults(result);
        first.opticsChanged(vendorPhysicalKey, vendorMasterKey);
        results.put(session, first);
        return true;
    }

    public Selection read(Object module) throws ReflectiveOperationException {
        if (!moduleType.isInstance(module)) return Selection.UNAVAILABLE;
        Object manager = cameraManager.invoke(module);
        Object proxy = manager == null ? null : cameraProxy.invoke(manager);
        if (proxy == null) return Selection.UNAVAILABLE;
        CameraCaptureSession session = (CameraCaptureSession) captureSession.invoke(proxy);
        if (session == null) return Selection.UNAVAILABLE;

        CaptureResult result = resultFor(session);
        if (result == null) return new Selection(proxy, session, LensProfile.UNKNOWN, null, null, null);
        String physicalId = activePhysicalId(result);
        Long timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP);
        Integer vendorPhysical = aurora ? readVendor(result, vendorPhysicalTag) : null;
        LensProfile profile = aurora ? resolve(proxy, result, physicalId, vendorPhysical) : LensProfile.UNKNOWN;
        if (captureSession.invoke(proxy) != session || cameraProxy.invoke(manager) != proxy) {
            return Selection.UNAVAILABLE;
        }
        return new Selection(proxy, session, profile, physicalId, vendorPhysical, timestamp);
    }

    private synchronized CaptureResult resultFor(CameraCaptureSession session) {
        SessionResults observed = results.get(session);
        return observed == null ? null : observed.result;
    }

    private LensProfile resolve(Object proxy, CaptureResult result, String physicalId, Integer vendorPhysical)
            throws ReflectiveOperationException {
        Object registry = roleRegistry.invoke(null);
        LensProfile fromAndroid = mappedRole(registry, numericCameraId(physicalId));
        LensProfile fromVendor = mappedRole(registry, vendorPhysical);
        if (fromAndroid != LensProfile.UNKNOWN && fromVendor != LensProfile.UNKNOWN && fromAndroid != fromVendor) {
            return LensProfile.UNKNOWN;
        }
        if (fromAndroid != LensProfile.UNKNOWN) return fromAndroid;
        if (fromVendor != LensProfile.UNKNOWN) return fromVendor;
        if (physicalId != null || vendorPhysical != null) return LensProfile.UNKNOWN;

        Object capabilities = cameraCapabilities.invoke(proxy);
        CameraCharacteristics metadata = capabilities == null ? null : (CameraCharacteristics) characteristics.get(capabilities);
        if (isStandaloneRear(metadata)) {
            return mappedRole(registry, openedCameraId.getInt(proxy));
        }
        // The optional OEM master tag has its own 1..4 enum. The OEM parser's missing-tag default is excluded.
        Integer master = readVendor(result, vendorMasterTag);
        if (master == null) return LensProfile.UNKNOWN;
        switch (master) {
            case 1: return LensProfile.ULTRAWIDE;
            case 2: return LensProfile.MAIN;
            case 3: return LensProfile.FLOATING_TELE;
            case 4: return LensProfile.PERISCOPE_TELE;
            default: return LensProfile.UNKNOWN;
        }
    }

    private LensProfile mappedRole(Object registry, Integer id) throws ReflectiveOperationException {
        if (registry == null || id == null || id < 0) return LensProfile.UNKNOWN;
        return LensProfile.forVendorRole("aurora", (Integer) lookupRole.invoke(registry, id));
    }

    private Integer readVendor(CaptureResult result, Object tag) throws ReflectiveOperationException {
        return (Integer) vendorResult.invoke(null, result, tag, 0xdead);
    }

    private static String activePhysicalId(CaptureResult result) {
        String id = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
        return id == null || id.isEmpty() ? null : id;
    }

    private static Integer numericCameraId(String value) {
        if (value == null) return null;
        try {
            int id = Integer.parseInt(value);
            return id >= 0 && Integer.toString(id).equals(value) ? id : null;
        } catch (NumberFormatException opaqueId) {
            return null;
        }
    }

    private static boolean isStandaloneRear(CameraCharacteristics metadata) {
        if (metadata == null || !metadata.getPhysicalCameraIds().isEmpty()
                || !Objects.equals(metadata.get(CameraCharacteristics.LENS_FACING), CameraCharacteristics.LENS_FACING_BACK)) {
            return false;
        }
        int[] capabilities = metadata.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (capabilities == null || capabilities.length == 0) return false;
        for (int capability : capabilities) {
            if (capability == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) return false;
        }
        return true;
    }

    private static final class SessionResults {
        CaptureResult result;
        private String physicalId;
        private Integer vendorPhysicalId;
        private Integer vendorMasterId;
        private boolean vendorPhysicalReadable = true;
        private boolean vendorMasterReadable = true;

        SessionResults(CaptureResult result) {
            this.result = result;
        }

        boolean update(CaptureResult candidate) {
            if (candidate.getFrameNumber() <= result.getFrameNumber()) return false;
            result = candidate;
            return true;
        }

        boolean opticsChanged(CaptureResult.Key<Integer> physicalKey, CaptureResult.Key<Integer> masterKey) {
            String physical = activePhysicalId(result);
            Integer vendorPhysical = null;
            if (physicalKey != null && vendorPhysicalReadable) {
                try {
                    vendorPhysical = result.get(physicalKey);
                } catch (IllegalArgumentException | UnsupportedOperationException unsupportedTag) {
                    vendorPhysicalReadable = false;
                }
            }

            Integer master = null;
            if (physical == null && vendorPhysical == null && masterKey != null && vendorMasterReadable) {
                try {
                    master = result.get(masterKey);
                } catch (IllegalArgumentException | UnsupportedOperationException unsupportedTag) {
                    vendorMasterReadable = false;
                }
            }

            boolean changed = !Objects.equals(physicalId, physical) || !Objects.equals(vendorPhysicalId, vendorPhysical)
                    || !Objects.equals(vendorMasterId, master);
            physicalId = physical;
            vendorPhysicalId = vendorPhysical;
            vendorMasterId = master;
            return changed;
        }
    }

    public static final class Selection {
        public static final Selection UNAVAILABLE = new Selection(null, null, LensProfile.UNKNOWN, null, null, null);

        private final Object proxy;
        public final CameraCaptureSession sessionToken;
        public final LensProfile profile;
        public final int vendorRoleId;
        public final String physicalCameraId;
        public final Integer vendorPhysicalCameraId;
        public final Long sensorTimestampNs;

        private Selection(Object proxy, CameraCaptureSession session, LensProfile profile, String physicalId,
                Integer vendorPhysicalId, Long timestamp) {
            this.proxy = proxy;
            sessionToken = session;
            this.profile = profile;
            vendorRoleId = profile.vendorRoleId;
            physicalCameraId = physicalId;
            vendorPhysicalCameraId = vendorPhysicalId;
            sensorTimestampNs = timestamp;
        }

        public boolean sameCamera(Selection other) {
            return other != null && proxy == other.proxy && sessionToken == other.sessionToken
                    && vendorRoleId == other.vendorRoleId
                    && Objects.equals(physicalCameraId, other.physicalCameraId)
                    && Objects.equals(vendorPhysicalCameraId, other.vendorPhysicalCameraId);
        }
    }
}
