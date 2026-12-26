package org.phoenixpersonal.gr.palette;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.FrameMetrics;
import android.view.Window;
import java.util.Objects;
import org.json.JSONException;
import org.json.JSONObject;

/** Foreground diagnostics only. The visible panel owns this instance and calls its methods on main. */
public final class CameraDiagnosticSampler {
    static final long WINDOW_MS = 8_000;
    private static final String TAG = "PhoenixSampler";
    private static final String PREF = "phoenix_diagnostic_thermal";
    private static final String LEVEL = "pause_level";
    private final Activity owner;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
    private final Runnable timeout = () -> finish("time_limit");
    private final SharedPreferences preferences;
    private DiagnosticThermalGate gate;
    private DiagnosticFrameWindow frames = new DiagnosticFrameWindow();
    private PowerManager power;
    private PowerManager.OnThermalStatusChangedListener thermalListener;
    private BroadcastReceiver batteryListener;
    private Window.OnFrameMetricsAvailableListener frameListener;
    private boolean attached;
    private String batterySource = "unavailable";
    private String reason = "not_started";
    private String requestStatus = "none";
    private long lastBatteryObservation = -1;
    private long started = -1, ended = -1;
    private JSONObject startReading, endReading;

    public CameraDiagnosticSampler(Activity owner, Runnable onChange) {
        this.owner = owner;
        this.changed = onChange;
        preferences = owner.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        gate = readGate();
    }

    private DiagnosticThermalGate readGate() {
        return new DiagnosticThermalGate(preferences.getInt(LEVEL, DiagnosticThermalGate.FIRST_CHECK));
    }

    public void attach() {
        if (attached) return;
        attached = true;
        gate = readGate();
        batterySource = "unavailable";
        lastBatteryObservation = -1;
        power = owner.getSystemService(PowerManager.class);
        if (power != null) {
            PowerManager.OnThermalStatusChangedListener callback = new PowerManager.OnThermalStatusChangedListener() {
                @Override public void onThermalStatusChanged(int status) {
                    if (thermalListener == this) observe(gate.tenths, status, false);
                }
            };
            try {
                // The default overload delivers callbacks on the context's main executor.
                power.addThermalStatusListener(callback);
                thermalListener = callback;
            } catch (RuntimeException e) { Log.w(TAG, "Thermal listener unavailable", e); }
        }
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent value) {
                if (batteryListener != this || !Intent.ACTION_BATTERY_CHANGED.equals(value.getAction())) return;
                readBattery(value, isInitialStickyBroadcast() ? "initial_sticky" : "broadcast", gate.thermal);
            }
        };
        Intent sticky = null;
        try {
            sticky = owner.registerReceiver(receiver, filter);
            batteryListener = receiver;
        } catch (RuntimeException e) {
            Log.w(TAG, "Battery listener unavailable", e);
        }
        readBattery(sticky, "initial_sticky", readThermal());
        changed.run();
    }

    private int readThermal() {
        if (power == null) return -1;
        try { return power.getCurrentThermalStatus(); }
        catch (RuntimeException e) {
            Log.w(TAG, "Current thermal status unavailable", e);
            return -1;
        }
    }

    private void readBattery(Intent intent, String source, int thermal) {
        int value = Integer.MIN_VALUE;
        if (intent != null && Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())
                && intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) {
            value = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        }
        batterySource = value == Integer.MIN_VALUE ? "unavailable" : source;
        lastBatteryObservation = SystemClock.elapsedRealtime();
        observe(value == Integer.MIN_VALUE ? null : Integer.valueOf(value), thermal, true);
    }

    private void observe(Integer temperature, int status, boolean batteryObservation) {
        boolean different = !Objects.equals(temperature, gate.tenths) || gate.thermal != status;
        int oldLevel = gate.latch;
        boolean wasReady = gate.ready;
        gate.observe(temperature, status, SystemClock.elapsedRealtime(), batteryObservation);
        if (gate.latch != oldLevel) saveGate();
        if (isSampling() && !gate.allowShortSample()) finish("thermal_gate");
        else if (different || wasReady != gate.ready || oldLevel != gate.latch) changed.run();
    }

    private void saveGate() {
        preferences.edit().putInt(LEVEL, gate.latch).apply();
    }

    private void readCurrent() {
        Intent sticky = null;
        try { sticky = owner.registerReceiver(null, filter); }
        catch (RuntimeException e) { Log.w(TAG, "Current battery status unavailable", e); }
        readBattery(sticky, "manual_sticky", readThermal());
    }

    public void refresh() {
        if (!attached) return;
        readCurrent();
        changed.run();
    }

    public boolean confirmResume() {
        if (!attached) return false;
        readCurrent();
        boolean accepted = monitored() && gate.confirm();
        // A pause survives process exit. Approval belongs only to this foreground owner.
        if (accepted) preferences.edit().remove(LEVEL).apply();
        requestStatus = accepted ? "cooling_confirmed" : "confirmation_unavailable";
        changed.run();
        return accepted;
    }

    private boolean monitored() { return batteryListener != null && thermalListener != null; }

    public void start() {
        if (!attached || isSampling()) return;
        readCurrent();
        if (!monitored() || !gate.allowShortSample()) {
            requestStatus = monitored() ? "blocked_by_gate" : "monitor_unavailable";
            changed.run();
            return;
        }
        Window.OnFrameMetricsAvailableListener callback = new Window.OnFrameMetricsAvailableListener() {
            @Override public void onFrameMetricsAvailable(Window window, FrameMetrics frame, int dropped) {
                if (frameListener != this || window != owner.getWindow()) return;
                if (SystemClock.elapsedRealtime() - started >= WINDOW_MS) { finish("time_limit"); return; }
                frames.add(frame.getMetric(FrameMetrics.TOTAL_DURATION),
                        frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
                        frame.getMetric(FrameMetrics.DEADLINE), frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1,
                        dropped);
                if (frames.received == DiagnosticFrameWindow.LIMIT) finish("capacity");
            }
        };
        try { owner.getWindow().addOnFrameMetricsAvailableListener(callback, main); }
        catch (RuntimeException e) {
            Log.w(TAG, "Window frame metrics unavailable", e);
            requestStatus = "window_unavailable";
            changed.run();
            return;
        }
        frames = new DiagnosticFrameWindow();
        started = SystemClock.elapsedRealtime();
        ended = -1;
        startReading = reading();
        endReading = null;
        frameListener = callback;
        reason = "running";
        requestStatus = "started";
        main.postDelayed(timeout, WINDOW_MS);
        changed.run();
    }

    public boolean isSampling() { return frameListener != null; }

    public void stop() { finish("user_stop"); }

    private void finish(String why) {
        if (!isSampling()) return;
        Window.OnFrameMetricsAvailableListener previous = frameListener;
        frameListener = null;
        main.removeCallbacks(timeout);
        ended = SystemClock.elapsedRealtime();
        reason = why;
        try { owner.getWindow().removeOnFrameMetricsAvailableListener(previous); }
        catch (IllegalArgumentException | IllegalStateException e) { Log.w(TAG, "Frame listener already retired", e); }
        // A completed foreground test takes one final reading. A thermal stop or owner exit must
        // use the observation already in hand and release immediately, without querying again.
        if (attached && !"thermal_gate".equals(why)) readCurrent();
        endReading = reading();
        if (attached) changed.run();
    }

    public void close() {
        if (!attached) return;
        attached = false;
        finish("owner_exit");
        gate.endSession();
        BroadcastReceiver receiver = batteryListener;
        batteryListener = null;
        if (receiver != null) {
            try { owner.unregisterReceiver(receiver); }
            catch (IllegalArgumentException e) { Log.w(TAG, "Battery receiver already retired", e); }
        }
        PowerManager.OnThermalStatusChangedListener callback = thermalListener;
        thermalListener = null;
        if (callback != null) {
            try { power.removeThermalStatusListener(callback); }
            catch (RuntimeException e) { Log.w(TAG, "Thermal listener removal failed", e); }
        }
        power = null;
    }

    private JSONObject reading() {
        try {
            return new JSONObject().put("battery_celsius", gate.tenths == null ? JSONObject.NULL : gate.tenths / 10.0)
                    .put("battery_source", batterySource).put("battery_observed_elapsed_ms",
                            lastBatteryObservation < 0 ? JSONObject.NULL : lastBatteryObservation)
                    .put("thermal_status", gate.thermal < 0 ? JSONObject.NULL : gate.thermal);
        } catch (JSONException e) { throw new IllegalStateException("Invalid thermal reading", e); }
    }

    public JSONObject snapshot() {
        try {
            long duration = started < 0 ? 0 : (isSampling() ? SystemClock.elapsedRealtime() : ended) - started;
            return reading().put("window_package", owner.getPackageName()).put("attached", attached)
                    .put("gate", gate.label()).put("thermal_monitor_registered", thermalListener != null)
                    .put("battery_monitor_registered", batteryListener != null).put("ready_to_confirm", gate.ready)
                    .put("sampling", isSampling()).put("request_status", requestStatus).put("finish_reason", reason)
                    .put("start_reading", startReading == null ? JSONObject.NULL : startReading)
                    .put("end_reading", endReading == null ? JSONObject.NULL : endReading)
                    .put("elapsed_ms", duration).put("limit_ms", WINDOW_MS).put("capacity", DiagnosticFrameWindow.LIMIT)
                    .put("frames", frames.snapshot());
        } catch (JSONException e) { throw new IllegalStateException("Invalid sampler summary", e); }
    }

    public String statusText() {
        String temperature = gate.tenths == null ? "未知" : (gate.tenths / 10.0) + " ℃";
        String thermal = gate.thermal < 0 ? "未知" : String.valueOf(gate.thermal);
        String state;
        if (!attached) state = "已退出";
        else if (!monitored()) state = "系统监测不可用，已暂停短测";
        else if (gate.ready) state = "已符合冷却条件，可确认恢复";
        else if (gate.latch == DiagnosticThermalGate.ALL_PAUSED) state = "所有测试暂停";
        else if (gate.latch == DiagnosticThermalGate.HIGH_LOAD_PAUSED) state = "高负载测试暂停";
        else if (gate.latch == DiagnosticThermalGate.FIRST_CHECK) state = "本次打开诊断后需确认冷却";
        else if (!gate.allowShortSample()) state = "缺少系统读数，已暂停短测";
        else state = isSampling() ? "正在测量当前窗口" : "可开始短测";
        if (attached && monitored() && !gate.ready && gate.latch != DiagnosticThermalGate.OPEN) {
            state += "。低于 38 ℃ 后，间隔 60 秒刷新，再确认恢复";
        }
        if ("window_unavailable".equals(requestStatus)) state += "。当前窗口未提供帧统计";
        return "电池温度 " + temperature + " · 系统热等级 " + thermal + "\n" + state;
    }
}
