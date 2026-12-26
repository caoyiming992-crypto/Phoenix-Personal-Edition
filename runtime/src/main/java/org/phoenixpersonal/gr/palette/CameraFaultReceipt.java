package org.phoenixpersonal.gr.palette;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.LinkedBlockingQueue;

/** A dedicated, optional, write-only fault receipt. The camera options grant is never used here. */
public final class CameraFaultReceipt {
    public static final Uri URI = Uri.parse("content://org.phoenixpersonal.gr.diagnostics/fault");
    public enum Code {
        CONFIG_DENIED, CONFIG_NO_RESPONSE, CONFIG_INVALID, CONFIG_PROVIDER_ERROR,
        HOST_UNAVAILABLE, ROOT_INCOMPATIBLE, PACKAGE_MISMATCH, LOADER_MISMATCH, ABI_UNAVAILABLE
    }
    private static final long[] lastAttempt = new long[Code.values().length];
    private static final ExecutorService WRITER = new ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(Code.values().length), r -> new Thread(r, "phoenix-fault-receipt"));

    private CameraFaultReceipt() {}

    static Code classify(String stage, String state) {
        if ("config".equals(stage)) {
            switch (state) {
                case "DENIED": return Code.CONFIG_DENIED;
                case "NO_RESPONSE": return Code.CONFIG_NO_RESPONSE;
                case "INVALID": return Code.CONFIG_INVALID;
                case "PROVIDER_ERROR": return Code.CONFIG_PROVIDER_ERROR;
                default: return null;
            }
        }
        if ("attach".equals(stage)) {
            if ("host_unavailable".equals(state)) return Code.HOST_UNAVAILABLE;
            if ("root_or_geometry_incompatible".equals(state)) return Code.ROOT_INCOMPATIBLE;
        }
        if ("host_identity".equals(stage) && state.endsWith(" observation=rejected")) {
            if (state.startsWith("cached_loader_mismatch ")) return Code.LOADER_MISMATCH;
            if (state.startsWith("package_mismatch ")) return Code.PACKAGE_MISMATCH;
            if (state.startsWith("preview_abi_unavailable ")) return Code.ABI_UNAVAILABLE;
        }
        return null;
    }

    public static void observe(Activity owner, String stage, String state, int generation) {
        Code code = classify(stage, state);
        if (code == null || owner == null) return;
        Context app = owner.getApplicationContext();
        if (app.checkUriPermission(URI, Process.myPid(), Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED) return;
        long now = SystemClock.elapsedRealtime();
        synchronized (lastAttempt) {
            long before = lastAttempt[code.ordinal()];
            if (before != 0 && now - before < 60_000) return;
            lastAttempt[code.ordinal()] = now;
        }
        try {
            WRITER.execute(() -> {
                ContentValues value = new ContentValues(2);
                value.put("code", code.name());
                value.put("generation", generation);
                try {
                    app.getContentResolver().insert(URI, value);
                } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
                    Log.w("PhoenixDiagnostics", "Fault receipt unavailable: " + e.getClass().getSimpleName());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            Log.w("PhoenixDiagnostics", "Fault receipt queue full");
        }
    }
}
