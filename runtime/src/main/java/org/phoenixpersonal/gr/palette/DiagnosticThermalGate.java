package org.phoenixpersonal.gr.palette;

import android.os.PowerManager;

/** State of optional diagnostics. An interrupted foreground observation cannot count toward cooling. */
final class DiagnosticThermalGate {
    static final int OPEN = 0, FIRST_CHECK = 1, HIGH_LOAD_PAUSED = 2, ALL_PAUSED = 3;
    static final long COOLING_MS = 60_000;
    int latch;
    Integer tenths;
    int thermal = -1;
    private long coolSince = -1;
    boolean ready;

    DiagnosticThermalGate(int saved) {
        // Camera and Addon have independent UIDs. A persisted OPEN cannot attest to the
        // other host's last temperature or to the start of this foreground session.
        latch = saved == ALL_PAUSED || saved == HIGH_LOAD_PAUSED ? saved : FIRST_CHECK;
    }

    void endSession() {
        if (latch == OPEN) latch = FIRST_CHECK;
        coolSince = -1;
        ready = false;
    }

    void observe(Integer temperature, int status, long now, boolean batteryObservation) {
        tenths = temperature;
        thermal = status >= PowerManager.THERMAL_STATUS_NONE && status <= PowerManager.THERMAL_STATUS_SHUTDOWN
                ? status : -1;
        if ((tenths != null && tenths >= 450) || thermal >= PowerManager.THERMAL_STATUS_SEVERE) {
            latch = ALL_PAUSED;
        } else if (tenths != null && tenths >= 420 && latch < HIGH_LOAD_PAUSED) {
            latch = HIGH_LOAD_PAUSED;
        }
        if (latch == OPEN || tenths == null || tenths >= 380 || thermal < 0
                || thermal >= PowerManager.THERMAL_STATUS_SEVERE) {
            coolSince = -1;
            ready = false;
        } else if (batteryObservation) {
            if (coolSince < 0) coolSince = now;
            ready = now - coolSince >= COOLING_MS;
        }
    }

    boolean allowShortSample() { return latch == OPEN && tenths != null && thermal >= 0; }

    boolean confirm() {
        if (!ready) return false;
        latch = OPEN;
        coolSince = -1;
        ready = false;
        return true;
    }

    String label() {
        switch (latch) {
            case ALL_PAUSED: return "all_tests_paused";
            case HIGH_LOAD_PAUSED: return "high_load_paused";
            case FIRST_CHECK: return "initial_confirmation";
            default: return allowShortSample() ? "open" : "reading_unknown";
        }
    }
}
