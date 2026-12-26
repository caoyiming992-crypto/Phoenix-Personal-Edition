package org.phoenixpersonal.gr;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import org.json.JSONException;
import org.phoenixpersonal.gr.palette.CameraUiOptions;

/** Exposes only this small options snapshot; there is no external write or file API. */
public final class CameraOptionsProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri uri, String[] cols, String where, String[] args, String order) {
        if (Binder.getCallingUid() != Process.myUid() && !"com.android.camera".equals(getCallingPackage()))
            throw new SecurityException("Only the scoped camera can read its UI options");
        if (!CameraUiOptions.URI.equals(uri)) throw new IllegalArgumentException("Unknown URI");
        MatrixCursor result = new MatrixCursor(new String[]{CameraUiOptions.VALUE}, 1);
        try {
            result.addRow(new Object[]{CameraUiOptions.local(getContext()).json().toString()});
        } catch (JSONException e) { throw new IllegalStateException("Invalid stored camera options", e); }
        return result;
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri,String where,String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri,ContentValues values,String where,String[] args) { throw new UnsupportedOperationException(); }
}
