package org.phoenixpersonal.gr.capture;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.widget.Toast;
import java.io.*;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import org.phoenixpersonal.gr.color.ColorRecipeStore;

/** User-selected SAF streams are opened by the camera UID, including after picker recreation. */
final class CameraLutDocuments {
    static final int IMPORT = 0x5ac4, BACKUP = 0x5ac5, RESTORE = 0x5ac6, CUBE = 0x5ac7;
    private static final String STATE = "org.phoenixpersonal.gr.personalLutDocument";
    private static final WeakHashMap<Activity,Integer> pending = new WeakHashMap<>();

    static void save(Activity a, Bundle state) { state.putInt(STATE,pending.getOrDefault(a,0)); }
    static void restore(Activity a, Bundle state) {
        int code = state == null ? 0 : state.getInt(STATE,0);
        if (code >= IMPORT && code <= CUBE) pending.put(a,code);
    }

    static void choose(Activity a,int code) {
        if (pending.containsKey(a)) return;
        Intent picker=new Intent(code==BACKUP ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(code==IMPORT ? "image/png" : code==CUBE ? "*/*" : "application/zip");
        if (code==BACKUP) picker.putExtra(Intent.EXTRA_TITLE,"Phoenix-camera-recipes.zip");
        pending.put(a,code);
        try { a.startActivityForResult(picker,code); }
        catch (ActivityNotFoundException | SecurityException e) { pending.remove(a); tell(a,e.toString()); }
    }

    static boolean result(Activity a,int code,int result,Intent reply,Executor io) {
        if (!Integer.valueOf(code).equals(pending.get(a))) return false;
        pending.remove(a);
        Uri uri=reply==null ? null : reply.getData();
        if (result!=Activity.RESULT_OK || uri==null || !"content".equals(uri.getScheme())) return true;
        io.execute(() -> {
            try {
                PersonalLuts assets=new PersonalLuts(a.getFilesDir());
                ColorRecipeStore store=ColorRecipeStore.open(new File(a.getFilesDir(),CameraPaletteHost.CATALOG_FILE),assets);
                if (code==IMPORT || code==CUBE) {
                    String name="个人 LUT";
                    try (Cursor cursor=a.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)) {
                        if (cursor!=null && cursor.moveToFirst() && !cursor.isNull(0)) {
                            String label=cursor.getString(0).replaceFirst("(?i)\\.(png|cube)$","").trim();
                            if (!label.isEmpty()) name=label;
                        }
                    }
                    try (InputStream in=input(a,uri)) {
                        InputStream png = code==CUBE ? new ByteArrayInputStream(CameraCubeImport.toPng(a.getClassLoader(),in)) : in;
                        name=assets.importPng(png,name,store).name;
                    }
                    CameraPaletteHost.updatedLutCatalog(a,store,false);
                    tell(a,"已加入相机配方：" + name);
                } else if (code==BACKUP) {
                    String snapshot=store.backup();
                    ParcelFileDescriptor fd=a.getContentResolver().openFileDescriptor(uri,"rw");
                    if (fd==null) throw new IOException("无法打开目标文档");
                    try (OutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
                        if (fd.getStatSize()!=0) throw new IOException("请选择新的空文档");
                        assets.exportZip(out,snapshot);
                    }
                    tell(a,"相机配方、草稿和引用的个人 LUT 已备份");
                } else {
                    String previous=store.backup(), incoming;
                    try (InputStream in=input(a,uri)) { incoming=assets.readZip(in,null,null,null); }
                    a.runOnUiThread(() -> {
                        if (a.isFinishing() || a.isDestroyed()) return;
                        new AlertDialog.Builder(a).setTitle("恢复相机配方与个人 LUT")
                            .setMessage("将替换相机配方、分组和各镜头草稿，并恢复它们引用的图集。")
                            .setNegativeButton(android.R.string.cancel,null)
                            .setPositiveButton("恢复",(d,w)->io.execute(()->{
                                try (InputStream in=input(a,uri)) {
                                    assets.readZip(in,incoming,store,previous);
                                    CameraPaletteHost.updatedLutCatalog(a,store,true);
                                    tell(a,"相机配方与个人 LUT 已恢复");
                                } catch (RuntimeException | IOException e) { tell(a,e.toString()); }
                            })).show();
                    });
                }
            } catch (RuntimeException | IOException e) { tell(a,e.toString()); }
        });
        return true;
    }

    private static InputStream input(Activity a,Uri uri) throws IOException {
        InputStream in=a.getContentResolver().openInputStream(uri);
        if (in==null) throw new IOException("无法读取所选文档");
        return in;
    }

    private static void tell(Activity a,String message) {
        a.runOnUiThread(()->{ if (!a.isDestroyed()) Toast.makeText(a,message,Toast.LENGTH_LONG).show(); });
    }
}
