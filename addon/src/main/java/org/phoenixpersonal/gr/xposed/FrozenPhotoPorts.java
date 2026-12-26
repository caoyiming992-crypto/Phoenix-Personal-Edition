package org.phoenixpersonal.gr.xposed;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Links only the camera and already-loaded original Bridge endpoints used by the stock Photos panel. */
final class FrozenPhotoPorts {
    static final int PHOTO = 0xa3;
    private static final String GALLERY = "GALLERY_";
    private static final String TOKEN = "prometheus_gallery_filter_";

    final Method viewCreated;
    private final Field currentMode;
    private final Field deviceCapabilities;
    private final Method supportsMivi;
    private final Method front;
    private final Method captureIntent;
    private final Method globalSettings;
    private final Method heic;
    private final Method runningSettings;
    private final Method runningComponent;
    private final Class<?> liveType;
    private final Method live;
    private final Field items;
    private final Field filter;
    private final Field degree;
    private final Field itemValue;
    private final Method componentValue;
    private final Method canClick;
    private final Method nativeSelect;
    private final Method nativeStrength;
    final Method slotForToken;
    final Method slotName;
    final Method pathForToken;
    private final Object[] filterEnums;
    final String originalValue;

    FrozenPhotoPorts(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> fragment = type(loader, "com.android.camera.fragment.Y");
        Class<?> filterBase = type(loader, "O9.i");
        Class<?> component = type(loader, "com.android.camera.data.data.c");
        Class<?> store = type(loader, "com.prometheus.camera.filters.CustomLutStore");
        if (store.getClassLoader() != loader) throw new ClassNotFoundException("Phoenix Camera Bridge stores not in camera loader");
        viewCreated = declared(fragment, "onViewCreated", void.class, View.class, Bundle.class);
        currentMode = declaredField(type(loader, "com.android.camera.fragment.h"), "mCurrentMode", int.class);
        Class<?> capabilities = type(loader, "Je.c");
        deviceCapabilities = declaredField(type(loader, "Je.c$b"), "a", capabilities);
        supportsMivi = declared(capabilities, "k2", boolean.class);
        Class<?> cameraSettings = type(loader, "com.android.camera.data.data.j");
        front = declared(cameraSettings, "v0", boolean.class);
        heic = declared(cameraSettings, "F0", boolean.class);
        Class<?> repositories = type(loader, "g2.a");
        Class<?> global = type(loader, "u2.Q");
        globalSettings = declared(repositories, "g", global);
        captureIntent = declared(global, "O", boolean.class);
        runningSettings = declared(repositories, "a", type(loader, "r2.f1"));
        runningComponent = declared(type(loader, "Wh.b"), "x", Object.class, Class.class);
        liveType = type(loader, "r2.B");
        live = declared(liveType, "isSwitchOn", boolean.class, int.class);
        items = declaredField(filterBase, "Q", ArrayList.class);
        filter = declaredField(filterBase, "O", type(loader, "r2.a"));
        degree = declaredField(filterBase, "S", type(loader, "v2.T"));
        itemValue = declaredField(type(loader, "com.android.camera.data.data.d"), "q", String.class);
        componentValue = declared(component, "getComponentValue", String.class, int.class);
        canClick = declared(type(loader, "com.android.camera.fragment.b"), "isEnableClick", boolean.class);
        nativeSelect = declared(fragment, "Fr", void.class, int.class, boolean.class);
        nativeStrength = declared(filterBase, "k8", void.class, int.class, String.class);
        slotForToken = declared(store, "slotForToken", int.class, String.class);
        slotName = declared(store, "name", String.class, Context.class, int.class);
        pathForToken = declared(store, "pathForToken", String.class, Context.class, String.class);
        originalValue = Integer.toString(declaredField(type(loader, "i3.b"), "N", int.class).getInt(null));
        filterEnums = type(loader, "o3.d").getEnumConstants();
        if (filterEnums == null) throw new ClassNotFoundException("Frozen native filter enum ABI changed");
    }

    // Restrict to the same supported still rail as the full Camera's NativePhotoRail.
    boolean photo(Object panel) throws ReflectiveOperationException {
        if (currentMode.getInt(panel) != PHOTO || !(Boolean) supportsMivi.invoke(deviceCapabilities.get(null))
                || (Boolean) front.invoke(null) || (Boolean) captureIntent.invoke(globalSettings.invoke(null))
                || (Boolean) heic.invoke(null)) return false;
        Object liveSettings = runningComponent.invoke(runningSettings.invoke(null), liveType);
        return liveSettings != null && !(Boolean) live.invoke(liveSettings, PHOTO);
    }

    List<String> visibleValues(Object panel) throws IllegalAccessException {
        ArrayList<?> nativeItems = (ArrayList<?>) items.get(panel);
        List<String> values = new ArrayList<>();
        if (nativeItems != null) {
            for (Object item : nativeItems) values.add((String) itemValue.get(item));
        }
        return values;
    }

    String customToken(String value) {
        if (value == null || value.isEmpty()) return null;
        int ordinal;
        try { ordinal = Integer.parseInt(value) & 0xffff; }
        catch (NumberFormatException ignored) { return null; }
        if (ordinal >= filterEnums.length) return null;
        String name = ((Enum<?>) filterEnums[ordinal]).name();
        return name.startsWith(GALLERY) ? TOKEN + name.substring(GALLERY.length()) : null;
    }

    static final class Selection {
        final String value;
        final int percent;

        Selection(String value, int percent) {
            this.value = value;
            this.percent = percent;
        }

        boolean matches(Selection other) {
            return other != null && value.equals(other.value) && percent == other.percent;
        }
    }

    Selection current(Object panel) throws ReflectiveOperationException {
        Object filterData = filter.get(panel);
        Object degreeData = degree.get(panel);
        if (filterData == null || degreeData == null) return null;
        String selected = (String) componentValue.invoke(filterData, PHOTO);
        String strength = (String) componentValue.invoke(degreeData, PHOTO);
        try {
            int percent = Integer.parseInt(strength);
            return selected != null && percent >= 0 && percent <= 100 ? new Selection(selected, percent) : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    boolean select(Object panel, String value, int percent) throws ReflectiveOperationException {
        if (!photo(panel) || !(Boolean) canClick.invoke(panel)) return false;
        List<String> values = visibleValues(panel);
        int index = values.indexOf(value);
        Selection before = current(panel);
        if (index < 0 || before == null) return false;
        if (!value.equals(before.value)) nativeSelect.invoke(panel, index, true);
        Selection selected = current(panel);
        if (selected == null || !value.equals(selected.value)) return false;
        if (selected.percent != percent) nativeStrength.invoke(panel, 0, Integer.toString(percent));
        return new Selection(value, percent).matches(current(panel));
    }

    private static Class<?> type(ClassLoader loader, String binaryName) throws ClassNotFoundException {
        return Class.forName(binaryName, false, loader);
    }

    private static Method declared(Class<?> owner, String name, Class<?> result, Class<?>... parameters)
            throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod(name, parameters);
        if (method.getReturnType() != result) throw new NoSuchMethodException(owner.getName() + "." + name + " return");
        return method;
    }

    private static Field declaredField(Class<?> owner, String name, Class<?> type) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        if (field.getType() != type) throw new NoSuchFieldException(owner.getName() + "." + name + " type");
        field.setAccessible(true);
        return field;
    }
}
