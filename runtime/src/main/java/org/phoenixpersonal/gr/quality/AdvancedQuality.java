package org.phoenixpersonal.gr.quality;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.LocaleList;
import android.util.Log;
import android.widget.Toast;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Enters the frozen Phoenix camera's native settings from the in-camera quality menu. */
public final class AdvancedQuality {
    private static final String CAMERA_PACKAGE = "com.android.camera";
    private static final String SETTINGS = CAMERA_PACKAGE + ".CameraPreferenceActivity";
    private static final String FRAGMENT = CAMERA_PACKAGE + ".fragment.settings.";
    private static final int PHOTO_MODE = 0xa3;
    private static final int VIDEO_CAPTURE_INTENT = 2;

    private AdvancedQuality() {}

    private enum Page {
        JPEG("原厂 JPEG 画质", "OEM JPEG quality", "ValueListPreferenceActivity_jpegquality"),
        FOCAL("主摄默认焦段", "Main camera default focal length", "ValueListPreferenceActivity_focal"),
        PHOTO("拍照设置", "Photo settings", "CameraCapturePreferenceFragment"),
        VIDEO("录像设置", "Video settings", "CameraCamcorderPreferenceFragment"),
        ADVANCED("进阶设置", "Advanced settings", "CameraAdvancePreferenceFragment");

        final String chinese;
        final String english;
        final String tag;

        Page(String chinese, String english, String tag) {
            this.chinese = chinese;
            this.english = english;
            this.tag = FRAGMENT + tag;
        }
    }

    public static void show(Activity activity, int personalJpegQuality) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()
                || !CAMERA_PACKAGE.equals(activity.getPackageName())
                || !(CAMERA_PACKAGE + ".Camera").equals(activity.getClass().getName())) {
            return;
        }
        LocaleList locales = activity.getResources().getConfiguration().getLocales();
        boolean chinese = !locales.isEmpty() && "zh".equals(locales.get(0).getLanguage());
        try {
            Session session = new Session(activity);
            if (session.isSettingsOpen()) {
                return;
            }
            List<Page> pages = new ArrayList<>();
            List<CharSequence> labels = new ArrayList<>();
            for (Page page : Page.values()) {
                if (session.available(page)) {
                    pages.add(page);
                    labels.add(chinese ? page.chinese : page.english);
                }
            }
            String title = chinese ? "高级画质" : "Advanced quality";
            if (personalJpegQuality > 0) {
                title += (chinese ? "\n个人调色 JPEG 二次编码固定为 "
                        : "\nPersonal JPEGs are re-encoded at quality ") + personalJpegQuality;
            }
            new AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setItems(labels.toArray(new CharSequence[0]),
                            (dialog, index) -> open(activity, pages.get(index), chinese))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            unavailable(activity, chinese, e);
        }
    }

    private static void open(Activity activity, Page page, boolean chinese) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        try {
            Session session = new Session(activity);
            if (session.isSettingsOpen() || !session.available(page)) {
                return;
            }
            session.open(page);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            unavailable(activity, chinese, e);
        }
    }

    private static void unavailable(Activity activity, boolean chinese, Throwable error) {
        Log.w("PhoenixQuality", "Could not open the native camera settings", error);
        Toast.makeText(activity, chinese ? "请从相机原厂入口打开设置"
                : "Open settings from the camera menu", Toast.LENGTH_SHORT).show();
    }

    private static final class Session {
        private final Activity activity;
        private final ClassLoader loader;
        private final Class<?> cameraClass;

        Session(Activity activity) {
            this.activity = activity;
            loader = activity.getClassLoader();
            cameraClass = activity.getClass();
        }

        private Class<?> type(String name) throws ClassNotFoundException {
            return Class.forName(name, false, loader);
        }

        boolean isSettingsOpen() throws ReflectiveOperationException {
            return (Boolean) cameraClass.getMethod("pf").invoke(activity);
        }

        private int mode() throws ReflectiveOperationException {
            return (Integer) cameraClass.getMethod("Ck").invoke(activity);
        }

        private Object launchSource() throws ReflectiveOperationException {
            return type("g2.a").getMethod("g").invoke(null);
        }

        private static int intentType(Object source) throws ReflectiveOperationException {
            return source.getClass().getField("u").getInt(source);
        }

        boolean available(Page page) {
            if (page != Page.JPEG && page != Page.FOCAL) {
                return true;
            }
            try {
                int mode = mode();
                if (mode != PHOTO_MODE || intentType(launchSource()) != 0) {
                    return false;
                }
                if (page == Page.FOCAL) {
                    // Confirm the OEM feature gate for the active Photo mode.
                    Class<?> configClass = type("Je.c");
                    Object config = type("Je.c$b").getField("a").get(null);
                    return (Boolean) configClass.getMethod("O1", int.class).invoke(config, mode);
                }
                Class<?> settings = type(FRAGMENT + "d");
                Object settingState = settings.getMethod("e").invoke(
                        settings.getConstructor(int.class).newInstance(mode));
                Class<?> stateClass = settingState.getClass();
                return stateClass.getField("a").getBoolean(settingState)
                        && !stateClass.getField("b").getBoolean(settingState);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                Log.w("PhoenixQuality", "Could not resolve OEM availability for " + page, e);
                return false;
            }
        }

        void open(Page page) throws ReflectiveOperationException {
            // Camera.a.Vg supplies these extras and marks the OEM navigation state after launch.
            // CameraPreferenceActivity.xq consumes the allowlisted target_tag.
            Object source = launchSource();
            int intentType = intentType(source);
            Intent target = new Intent()
                    .setClassName(CAMERA_PACKAGE, SETTINGS)
                    .putExtra("from_where", mode())
                    .putExtra("intent_type", intentType)
                    .putExtra("target_tag", page.tag);
            if (intentType == VIDEO_CAPTURE_INTENT) {
                target.putExtra("intent_video_quality", source.getClass().getField("v").getInt(source));
            }
            Class<?> intentStateClass = type("vr.m");
            Object intentState = cameraClass.getMethod("F7").invoke(activity);
            Object hostIntent = intentStateClass.getField("a").get(intentState);
            if ((Boolean) intentStateClass.getMethod("q", Intent.class).invoke(null, hostIntent)) {
                target.putExtra("StartActivityWhenLocked", true);
            }
            Class<?> navigationClass = type("Oh.c");
            Method markNavigation = cameraClass.getMethod("G2", navigationClass);
            Object settingsState = navigationClass.getField("c").get(null);
            activity.startActivity(target);
            markNavigation.invoke(activity, settingsState);
        }
    }
}
