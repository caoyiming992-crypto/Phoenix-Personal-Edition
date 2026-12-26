package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.color.ColorRecipes;
import org.phoenixpersonal.gr.nativecapture.CaptureStyle;

/** Small, pre-rendered thumbnails and representative fields for the bundled styles. */
final class PaletteStyleArt {
    private static final String DIRECTORY = "phoenix/palette/";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<WeakReference<Runnable>> WAITING = new ArrayList<>();
    private static volatile Map<String, Artwork> cache;
    private static Bitmap reference;
    private static Bitmap[] textures;
    private static boolean loading;

    private PaletteStyleArt() { }

    /** A caller that needs onReady should keep a strong reference to it until notified. */
    static synchronized void prepare(Context context, Runnable onReady) {
        if (cache != null) {
            if (onReady != null) post(new WeakReference<>(onReady));
            return;
        }
        if (onReady != null) WAITING.add(new WeakReference<>(onReady));
        if (loading) return;
        loading = true;
        Context application = context.getApplicationContext();
        AssetManager assets = (application == null ? context : application).getAssets();
        new Thread(() -> load(assets), "PhoenixPaletteStyleArt").start();
    }

    static Bitmap thumbnail(CaptureStyle style) {
        Artwork art = artwork(style == null ? null : style.id());
        return art == null ? null : art.thumbnail;
    }

    static Bitmap field(CaptureStyle style) {
        return fieldForId(style == null ? null : style.id());
    }

    static Bitmap fieldForId(String id) {
        Artwork art = artwork(id);
        return art == null ? null : art.field;
    }

    static Bitmap reference() { return cache == null ? null : reference; }

    static Bitmap referenceForId(String id) {
        Artwork art = artwork(id);
        return art == null ? reference() : art.input;
    }

    static Bitmap texture(int mode) { return cache == null ? null : textures[mode]; }

    private static Artwork artwork(String id) {
        Map<String, Artwork> ready = cache;
        return ready == null ? null : ready.get(id);
    }

    private static void load(AssetManager assets) {
        Map<String, Artwork> decoded = new HashMap<>();
        reference = decodeFile(assets, "r3/fields/bypass.png");
        decoded.put(null, decode(assets, "original", reference, true));
        for (ColorRecipe style : ColorRecipes.palettePresets()) {
            CaptureStyle nativeStyle = CaptureStyle.fromId(style.id);
            // The generator gives each revision the same neutral input as its classic parent.
            // Keep both film looks separate even when today's PNGs happen to match.
            int suffix = style.id.indexOf('-', 4);
            Artwork parent = suffix < 0 ? null : decoded.get(style.id.substring(0, suffix));
            Bitmap input = parent == null ? decodeFile(assets, "r3/fields/" + style.id + "-input.png") : parent.input;
            decoded.put(style.id, decode(assets, style.id, input, nativeStyle != null));
        }
        textures = new Bitmap[]{
                decodeFile(assets, "r2/texture_standard.png"),
                decodeFile(assets, "r2/texture_black.png"),
                decodeFile(assets, "r2/texture_white.png")
        };
        synchronized (PaletteStyleArt.class) {
            cache = decoded;
            loading = false;
            for (WeakReference<Runnable> listener : WAITING) post(listener);
            WAITING.clear();
        }
    }

    private static Artwork decode(AssetManager assets, String id, Bitmap input, boolean hasThumbnail) {
        Bitmap thumbnail = hasThumbnail ? decodeFile(assets, "r2/" + id.replace('-', '_') + "_thumb.png") : null;
        return new Artwork(thumbnail, decodeFile(assets, "r3/fields/" + id + ".png"), input);
    }

    private static Bitmap decodeFile(AssetManager assets, String name) {
        String path = DIRECTORY + name;
        try (InputStream stream = open(assets, path)) {
            Bitmap result = BitmapFactory.decodeStream(stream);
            if (result == null) Log.w("PhoenixPaletteStyleArt", "Invalid artwork " + path);
            return result;
        } catch (IOException e) {
            Log.w("PhoenixPaletteStyleArt", "Missing artwork " + path, e);
            return null;
        }
    }

    private static InputStream open(AssetManager assets, String path) throws IOException {
        // In the hooked camera the caller's AssetManager belongs to the vendor APK.
        InputStream resource = PaletteStyleArt.class.getClassLoader().getResourceAsStream("assets/" + path);
        return resource == null ? assets.open(path) : resource;
    }

    private static void post(WeakReference<Runnable> listener) {
        MAIN.post(() -> {
            Runnable ready = listener.get();
            if (ready != null) ready.run();
        });
    }

    private static final class Artwork {
        final Bitmap thumbnail;
        final Bitmap field;
        final Bitmap input;

        Artwork(Bitmap thumbnail, Bitmap field, Bitmap input) {
            this.thumbnail = thumbnail;
            this.field = field;
            this.input = input;
        }
    }
}
