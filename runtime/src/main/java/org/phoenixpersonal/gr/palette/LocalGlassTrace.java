package org.phoenixpersonal.gr.palette;

import android.util.Log;
import android.view.View;

/** Per-region transitions for the user's opt-in camera diagnostics. */
final class LocalGlassTrace {
    private static final String TAG = "PhoenixGlass";
    private final String region;
    private String lastState;
    private int lastMode, lastDepth, lastThermal;
    private boolean lastLimited, lastHardware, lastDetailed;

    LocalGlassTrace(String region) { this.region = region; }

    void record(View owner, String state, int mode, int depth, boolean watching,
                boolean deadlineLimited, boolean hardware) {
        boolean detailed = CameraUiOptions.diagnosticsEnabled();
        if (!detailed && !CameraDiagnostics.inCameraProcess()) {
            lastState = null;
            return;
        }
        if (!detailed && !lastDetailed && state.equals(lastState) && mode == lastMode) return;
        int thermal = watching ? LocalGlassThermal.current() : -1;
        if (detailed == lastDetailed && state.equals(lastState) && mode == lastMode && depth == lastDepth && thermal == lastThermal
                && deadlineLimited == lastLimited && hardware == lastHardware) return;
        lastState = state;
        lastMode = mode;
        lastDepth = depth;
        lastThermal = thermal;
        lastLimited = deadlineLimited;
        lastHardware = hardware;
        lastDetailed = detailed;
        CameraDiagnostics.glass(owner.getContext(),region,state,mode,depth,thermal,
                (hardware ? 1 : 0) | (deadlineLimited ? 2 : 0));
        if (!detailed) return;
        String oem = "";
        if ("mode-rail".equals(region)) {
            // The frozen camera's ex_.xml puts this blur in the More panel, outside the mode strip.
            View more = owner.getRootView().findViewById(0x7f0b0764);
            View blur = more == null ? null : more.findViewById(0x7f0b012a);
            oem = " oemMoreBlur=" + (blur == null ? "absent" : blur.isShown() ? "shown" : "hidden");
        }
        Log.i(TAG, "region=" + region + " state=" + state + " mode=" + mode + " depth=" + depth
                + " thermal=" + thermal + " deadlineLimited=" + deadlineLimited + " hardware=" + hardware + oem);
    }
}
