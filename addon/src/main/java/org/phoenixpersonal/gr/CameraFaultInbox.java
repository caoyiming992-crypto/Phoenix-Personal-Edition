package org.phoenixpersonal.gr;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.phoenixpersonal.gr.palette.CameraFaultReceipt;

/** Only the independently authorized Camera can send a fixed fault code and lifecycle generation. */
public final class CameraFaultInbox extends ContentProvider {
    private static final String CAMERA = "com.android.camera";
    private static final int WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private static final int CAPACITY = 24;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("phoenix_diagnostic_inbox", Context.MODE_PRIVATE);
    }
    public static boolean isEnabled(Context c) {
        if (!prefs(c).getBoolean("enabled", false)) return false;
        try {
            int uid = c.getPackageManager().getApplicationInfo(CAMERA, 0).uid;
            return c.checkUriPermission(CameraFaultReceipt.URI, -1, uid, WRITE) == PackageManager.PERMISSION_GRANTED;
        } catch (PackageManager.NameNotFoundException missing) {
            return false;
        }
    }
    public static synchronized void setEnabled(Context c, boolean enabled) {
        if (enabled) {
            c.grantUriPermission(CAMERA, CameraFaultReceipt.URI, WRITE);
            prefs(c).edit().putBoolean("enabled", true).apply();
        } else {
            prefs(c).edit().putBoolean("enabled", false).apply();
            c.revokeUriPermission(CameraFaultReceipt.URI, WRITE);
        }
    }
    public static JSONArray snapshot(Context c) {
        try {
            return new JSONArray(prefs(c).getString("receipts", "[]"));
        } catch (JSONException invalid) {
            throw new IllegalStateException("Invalid local fault receipt store", invalid);
        }
    }
    @Override public boolean onCreate() { return true; }
    @Override public Uri insert(Uri uri, ContentValues values) {
        Context c = getContext();
        synchronized (CameraFaultInbox.class) {
            if (!CameraFaultReceipt.URI.equals(uri) || !CAMERA.equals(getCallingPackage())
                    || !prefs(c).getBoolean("enabled", false)
                    || c.checkUriPermission(uri, Binder.getCallingPid(), Binder.getCallingUid(), WRITE)
                    != PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Exact diagnostic receipt grant required");
            if (values == null || values.size() != 2 || !(values.get("generation") instanceof Integer)
                    || !(values.get("code") instanceof String)) throw new IllegalArgumentException("Invalid receipt fields");
            CameraFaultReceipt.Code code = CameraFaultReceipt.Code.valueOf((String)values.get("code"));
            int generation = (Integer)values.get("generation");
            if (generation < 0) throw new IllegalArgumentException("Invalid generation");
            JSONArray history = snapshot(c);
            if (history.length() >= CAPACITY) history.remove(0);
            try {
                history.put(new JSONObject().put("receivedAtMs", System.currentTimeMillis())
                        .put("code", code.name()).put("generation", generation));
            } catch (JSONException invalid) { throw new IllegalStateException("Invalid receipt", invalid); }
            if (!prefs(c).edit().putString("receipts", history.toString()).commit())
                throw new IllegalStateException("Could not store fault receipt");
            return uri;
        }
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
