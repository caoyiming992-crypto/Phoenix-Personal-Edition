package org.phoenixpersonal.gr.palette;

import android.os.PowerManager;
import android.util.Log;
import android.view.View;
import java.util.LinkedHashSet;
import java.util.function.IntConsumer;

/** One thermal subscription in each UI process, released with the last optical region. */
final class LocalGlassThermal {
    private static final LinkedHashSet<IntConsumer> WATCHERS = new LinkedHashSet<>();
    private static PowerManager.OnThermalStatusChangedListener changed;
    private static PowerManager service;
    private static int status = -1;
    private static int generation;

    static int watch(View owner, IntConsumer watcher) {
        if (service == null) {
            PowerManager candidate = owner.getContext().getSystemService(PowerManager.class);
            if (candidate == null) return PowerManager.THERMAL_STATUS_MODERATE;
            try {
                int epoch = ++generation;
                changed = next -> { if (generation == epoch) publish(next); };
                candidate.addThermalStatusListener(changed);
                service = candidate;
            } catch (RuntimeException failure) {
                generation++;
                changed = null;
                Log.w("PhoenixPaletteOptics", "Thermal sampling unavailable", failure);
                return PowerManager.THERMAL_STATUS_MODERATE;
            }
            try {
                status = candidate.getCurrentThermalStatus();
            } catch (RuntimeException failure) {
                // The listener is already registered. Its next real callback can recover this region.
                status = -1;
                Log.w("PhoenixPaletteOptics", "Waiting for initial thermal callback", failure);
            }
        }
        WATCHERS.add(watcher);
        return status < 0 ? PowerManager.THERMAL_STATUS_MODERATE : status;
    }

    static int current() { return status; }

    static void unwatch(IntConsumer watcher) {
        WATCHERS.remove(watcher);
        if (WATCHERS.isEmpty() && service != null) stop();
    }

    private static void stop() {
        generation++;
        try { service.removeThermalStatusListener(changed); }
        catch (RuntimeException e) { Log.w("PhoenixPaletteOptics", "Thermal unsubscribe failed", e); }
        service = null;
        changed = null;
        status = -1;
    }

    private static void publish(int next) {
        status = next;
        for (IntConsumer watcher : WATCHERS.toArray(new IntConsumer[0])) watcher.accept(next);
    }
}
