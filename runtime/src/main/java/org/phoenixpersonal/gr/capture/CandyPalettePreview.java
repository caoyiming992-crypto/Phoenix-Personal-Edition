package org.phoenixpersonal.gr.capture;

import android.graphics.Bitmap;
import android.util.Log;
import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import org.phoenixpersonal.gr.color.ColorRecipes;
import org.phoenixpersonal.gr.palette.CameraUiOptions;
import org.phoenixpersonal.gr.palette.CameraDiagnostics;

/** Shared adapters for the frozen Camera's FilterRenderer and Candy SDK. */
public final class CandyPalettePreview {
    private static final String TAG = "PhoenixPalettePreview";
    private static final String ORIGINAL_NODE = "pe03r1_personal_original";
    private static final String STRENGTH = "@CubeLutEffect;cube_strength=";
    private static final ThreadLocal<Draw> DRAW = new ThreadLocal<>();
    // Keep uploaded Bitmaps alive until Candy detaches or rebinds. All access is on the render path.
    private static final WeakHashMap<Object, Installed> INSTALLED = new WeakHashMap<>();
    private static volatile Bindings bindings;
    private static volatile Graph graph;
    private static volatile Graph comparison;
    // Guarded by INSTALLED. The session has only lens/role metadata, never a View or renderer.
    private static PreviewRevisions.Session reportedSession;
    private static String reportedStyle;
    private static PreviewRevisions.Session recordedSession;
    private static String recordedStyle;

    private CandyPalettePreview() {}

    public static boolean install(ClassLoader loader) {
        return install(loader, null, null);
    }

    static synchronized boolean install(ClassLoader loader, ClassLoader definition, Consumer<String> refusal) {
        if (bindings != null) {
            if (bindings.loader == loader) return true;
            if (refusal != null) refusal.accept(hostIdentity(loader, definition));
            return false;
        }
        try {
            bindings = new Bindings(loader);
            return true;
        } catch (ReflectiveOperationException | LinkageError error) {
            if (refusal != null) refusal.accept("preview_abi_unavailable");
            Log.w(TAG, "Frozen Camera preview API unavailable", error);
            return false;
        }
    }

    // Compares objects that are already loaded. This observation never resolves classes or grants access.
    static String hostIdentity(ClassLoader context, ClassLoader definition) {
        Bindings api = bindings;
        if (api == null) return "preview_not_bound";
        return (api.loader == context ? "cached_loader_match" : "cached_loader_mismatch")
                + " definition_matches_cache=" + (definition == api.loader)
                + " context_matches_definition=" + (context == definition)
                + " engine_defined_by_activity_loader=" + (api.engineClass.getClassLoader() == definition)
                + " renderer_defined_by_activity_loader=" + (api.rendererClass.getClassLoader() == definition);
    }

    static boolean boundTo(ClassLoader loader) {
        Bindings api = bindings;
        return api != null && api.loader == loader;
    }

    public static void afterEffect(Object controller, Object engine) {
        Bindings api = bindings;
        if (api != null && (engine == null || api.engineClass.isInstance(engine))) {
            CameraPaletteHost.MAIN.post(() -> refresh(true));
        }
    }

    public static void afterSelection(Object controller) {
        if (bindings != null) CameraPaletteHost.MAIN.post(() -> refresh(true));
    }

    static boolean hasGraph() { return graph != null; }

    private static Graph comparisonTarget(CameraPaletteHost host) {
        Graph target = graph;
        if (target == null || !target.synthetic || target.renderer == null || host != CameraPaletteHost.active()
                || target.session != host.session() || host.preparing()) return null;
        PreviewRevisions.Frame<Bitmap> frame = host.frame(target.session);
        synchronized (INSTALLED) {
            Installed installed = INSTALLED.get(target.renderer);
            return frame != null && installed != null && installed.bitmap == frame.asset
                    && installed.matches(target.renderer) ? target : null;
        }
    }

    static boolean hasBoundFrame(CameraPaletteHost host, PreviewRevisions.Frame<Bitmap> frame) {
        Graph owner = graph;
        if (frame == null || owner == null || !owner.synthetic || host != CameraPaletteHost.active()
                || owner.session != frame.request.session || owner.session != host.session()) return false;
        synchronized (INSTALLED) {
            Installed installed = INSTALLED.get(owner.renderer);
            return installed != null && installed.confirmed == frame && installed.matches(owner.renderer)
                    && graph == owner;
        }
    }

    static boolean comparisonSupported(CameraPaletteHost host) { return comparisonTarget(host) != null; }

    static boolean showOriginal(CameraPaletteHost host, boolean held) {
        Graph target = held ? comparisonTarget(host) : comparison;
        if (target == null || target.session != host.session() || host != CameraPaletteHost.active()) return false;
        if (held && !nativeOriginal()) return false;
        comparison = held ? target : null;
        try {
            bindings.render.invoke(target.engine);
            return true;
        } catch (ReflectiveOperationException error) {
            comparison = null;
            Log.w(TAG, "Could not request comparison redraw", error);
            return false;
        }
    }

    static boolean nativeOriginal() {
        Bindings api = bindings;
        if (api == null) return false;
        try {
            return api.isOriginal(api.selected(api.instance.invoke(null)));
        } catch (ReflectiveOperationException error) {
            Log.w(TAG, "Could not read current native look", error);
            return false;
        }
    }

    /** Effective soft focus, including the installed Bridge's override for the current native filter. */
    static int nativeTexture() {
        Bindings api = bindings;
        if (api == null) return -1;
        try {
            Object controller = api.instance.invoke(null);
            int selection = api.selected(controller);
            if (!api.isOriginal(selection)) return -1;
            int mode = api.softFocusOrdinal(controller, selection);
            return mode == 0 || Bindings.isNativeMist(mode) ? mode : -1;
        } catch (ReflectiveOperationException error) {
            Log.w(TAG, "Could not read effective native soft focus", error);
            return -1;
        }
    }

    static void refresh(boolean userChange) {
        Bindings api = bindings;
        if (api == null) return;
        CameraPaletteHost host = CameraPaletteHost.active();
        Graph before = graph;
        try {
            Object controller = api.instance.invoke(null);
            int selection = api.selected(controller);
            boolean original = api.isOriginal(selection);
            if (host != null) host.onNativeSelection(original);
            Reference<?> link = (Reference<?>) api.engine.get(controller);
            Object engine = link == null ? null : link.get();
            if (engine != null && !api.engineClass.isInstance(engine)) engine = null;
            PreviewRevisions.Session session = host == null ? null : host.session();
            boolean synthetic = original && session != null && host.frame(session) != null;
            Graph previous = graph;
            boolean sameEngine = previous != null && previous.engine == engine;
            boolean restoreNative = sameEngine && previous.synthetic && original && !synthetic;
            if (previous != null && previous.synthetic && !sameEngine && api.ownsSynthetic(previous.renderer)) {
                api.enabled.invoke(previous.engine, api.node, false);
            }
            if (engine == null || session == null) {
                graph = null;
            } else {
                boolean insert = synthetic && (!sameEngine || !previous.synthetic || userChange);
                if (insert) {
                    // The same OEM filter node renders native mist before its 3D cube.
                    int soft = api.softFocusOrdinal(controller, selection);
                    // The blank LUT starts at 0% until the verified personal atlas is installed.
                    api.attributes.invoke(engine, api.node, new Object[] {
                            ORIGINAL_NODE, false, 64, 0, false, false, false, new float[6], false, soft
                    });
                    api.enabled.invoke(engine, api.node, true);
                }
                Object renderer = !synthetic ? null
                        : sameEngine && previous.renderer != null ? previous.renderer
                        : api.renderer.invoke(engine, api.node);
                graph = new Graph(engine, renderer, session, synthetic);
            }
            if (restoreNative) {
                // Release ownership before re-running the OEM path that restores the Bridge's mist-only node.
                int soft = api.softFocusOrdinal(controller, selection);
                if (Bindings.isNativeMist(soft)) api.restoreFilter.invoke(controller, engine);
                else api.enabled.invoke(engine, api.node, false);
            }
            if (engine != null && (session != null || restoreNative)) api.render.invoke(engine);
        } catch (ReflectiveOperationException error) {
            graph = null;
            Log.w(TAG, "Camera preview graph was unavailable", error);
        } finally {
            Graph next = graph;
            if (before != null && before.renderer != null && (next == null || before.renderer != next.renderer
                    || before.session != next.session || before.engine != next.engine || userChange)) {
                synchronized (INSTALLED) { INSTALLED.remove(before.renderer); }
                if (host != null) host.unbindPreview(before.session);
            }
            Graph held = comparison;
            Graph active = graph;
            if (held != null && (active == null || !active.synthetic || held.session != active.session
                    || held.renderer != active.renderer)) comparison = null;
            if (host != null) host.refreshDock();
        }
    }

    /** Null continues frozen rendering. A texture ID bypasses a stale/unready synthetic node. */
    public static Integer beforeRender(Object renderer, Object stage) {
        Bindings api = bindings;
        if (api == null || renderer.getClass() != api.rendererClass) return null;
        try {
            Object attributes = api.rendererAttributes.get(renderer);
            if (attributes == null) return null;
            String token = (String) api.token.get(attributes);
            boolean synthetic = ORIGINAL_NODE.equals(token);
            Graph target = graph;
            CameraPaletteHost host = CameraPaletteHost.active();
            PreviewRevisions.Session session = target == null ? null : target.session;
            boolean owns = synthetic && host != null && session != null && session == host.session()
                    && renderer == target.renderer && api.candyMode.getBoolean(renderer);
            PreviewRevisions.Frame<Bitmap> frame = owns ? host.frame(session) : null;
            if (synthetic && frame == null && !api.hasNativeMist(attributes)) {
                return (Integer) api.texture.invoke(api.source.get(stage));
            }

            Installed installed;
            synchronized (INSTALLED) { installed = INSTALLED.get(renderer); }
            Bitmap requested = frame == null ? null : frame.asset;
            if ((installed == null ? null : installed.bitmap) != requested
                    || (installed != null && !installed.matches(renderer))) api.reload.setBoolean(renderer, true);
            if (owns || installed != null) DRAW.set(new Draw(renderer, host, session, frame, synthetic, installed));
        } catch (ReflectiveOperationException error) {
            Log.w(TAG, "Could not read frozen renderer state", error);
        }
        return null;
    }

    public static void afterRender() { DRAW.remove(); }

    /** Called only from Candy g(Bitmap) inside the current Cu/k render scope. */
    public static boolean replaceAtlas(Object sdk) {
        Draw draw = DRAW.get();
        if (draw == null) return false;
        Bindings api = bindings;
        try {
            if (api.sdk.get(draw.renderer) != sdk) return false;
            long pointer = api.pointer.getLong(sdk);
            Installed accepted = null;
            if (draw.valid()) {
                Bitmap atlas = draw.frame.asset;
                if (pointer != 0 && (Boolean) api.setBitmap.invoke(null, pointer, atlas, -1)) {
                    accepted = new Installed(atlas, sdk, pointer);
                } else {
                    draw.host.acknowledge(draw.session, draw.frame, false);
                }
            }
            draw.installed = accepted;
            synchronized (INSTALLED) {
                if (accepted == null) INSTALLED.remove(draw.renderer);
                else INSTALLED.put(draw.renderer, accepted);
            }
            return accepted != null;
        } catch (ReflectiveOperationException error) {
            draw.installed = null;
            synchronized (INSTALLED) { INSTALLED.remove(draw.renderer); }
            if (draw.valid()) draw.host.acknowledge(draw.session, draw.frame, false);
            Log.w(TAG, "Could not bind the Candy atlas", error);
            return false;
        }
    }

    /** Preserve all native pipeline entries except this one CubeLutEffect mix scalar. */
    public static String configure(Object sdk, String script) {
        Draw draw = DRAW.get();
        if (draw == null || !draw.valid() || !usesSdk(draw, sdk)) return script;
        return strength(script, draw.displayStrength());
    }

    public static String update(Object sdk, String script) {
        Draw draw = DRAW.get();
        if (draw == null || !usesSdk(draw, sdk)) return script;
        draw.pendingScript = null;
        draw.nativeObserved = false;
        draw.nativeApplied = false;
        if (draw.valid() && draw.installed != null && draw.installed.bitmap == draw.frame.asset
                && draw.installed.matches(draw.renderer)) {
            int key = script == null ? -1 : script.indexOf(STRENGTH);
            if (key >= 0) {
                int start = key + STRENGTH.length();
                int end = script.indexOf(';', start);
                int nextNode = script.indexOf('@', start);
                if (end > start && (nextNode < 0 || nextNode > end) && script.indexOf(STRENGTH, start) < 0) {
                    draw.scriptedPercent = draw.displayStrength();
                    draw.pendingScript = strength(script, draw.scriptedPercent);
                    return draw.pendingScript;
                }
            }
            return script;
        }
        return draw.synthetic ? strength(script, 0) : script;
    }

    /** CandySDK.i discards updatePipeline's native boolean. Observe the original call in its actual draw. */
    public static void afterNativeUpdate(long handle, String script, boolean applied) {
        Draw draw = DRAW.get();
        if (draw != null && draw.pendingScript != null && draw.installed != null
                && draw.installed.handle == handle && draw.pendingScript.equals(script)) {
            draw.nativeObserved = true;
            draw.nativeApplied = applied;
        }
    }

    public static void afterUpdate(Object sdk, boolean returned) {
        Draw draw = DRAW.get();
        if (draw == null || !draw.valid() || !usesSdk(draw, sdk)) return;
        boolean delivered = returned && draw.pendingScript != null
                && draw.installed != null && draw.installed.matches(draw.renderer);
        boolean visible = delivered && (!draw.nativeObserved || draw.nativeApplied);
        boolean confirmed = delivered && draw.nativeObserved && draw.nativeApplied;
        draw.pendingScript = null;
        draw.nativeApplied = false;
        synchronized (INSTALLED) {
            if (draw.installed != INSTALLED.get(draw.renderer)) return;
            // A temporary comparison can keep an already confirmed main look, but cannot confirm a new one.
            if (visible && draw.scriptedPercent != draw.frame.request.recipe.strengthPercent) {
                if (!confirmed) draw.installed.confirmed = null;
                return;
            }
            if (draw.installed != null) {
                if (confirmed && draw.installed.confirmed != draw.frame &&
                        (CameraDiagnostics.inCameraProcess() || CameraUiOptions.diagnosticsEnabled())) {
                    String id = draw.frame.request.recipe.baseLutId;
                    String label = id == null ? "adjustments" : ColorRecipes.preset(id) == null ? "personal" : id;
                    if (CameraDiagnostics.inCameraProcess() && (recordedSession != draw.session || !label.equals(recordedStyle))) {
                        recordedSession = draw.session;
                        recordedStyle = label;
                        CameraDiagnostics.record(CameraDiagnostics.Stage.LUT,label,
                                CameraDiagnostics.revision(draw.frame.request.revision),draw.scriptedPercent);
                    }
                    if (CameraUiOptions.diagnosticsEnabled() && (reportedSession != draw.session || !label.equals(reportedStyle))) {
                        reportedSession = draw.session;
                        reportedStyle = label;
                        Log.i(TAG, "native LUT confirmed style=" + label + " revision=" + draw.frame.request.revision
                                + " strength=" + draw.scriptedPercent + " presented=unknown");
                    }
                }
                draw.installed.confirmed = confirmed ? draw.frame : null;
            }
        }
        draw.host.acknowledge(draw.session, draw.frame, visible);
    }

    static String strength(String script, int percent) {
        if (script == null) return null;
        int key = script.indexOf(STRENGTH);
        if (key < 0) return script;
        int start = key + STRENGTH.length();
        int end = script.indexOf(';', start);
        if (end < 0) return script;
        String amount = Float.toString(percent / 100f);
        return end - start == amount.length() && script.regionMatches(start, amount, 0, amount.length())
                ? script : script.substring(0, start) + amount + script.substring(end);
    }

    private static boolean usesSdk(Draw draw, Object sdk) {
        try {
            return bindings.sdk.get(draw.renderer) == sdk;
        } catch (IllegalAccessException error) {
            Log.w(TAG, "Could not match current Candy SDK", error);
            return false;
        }
    }

    public static void onRendererDetach(Object renderer) {
        Graph held = comparison;
        if (held != null && renderer == held.renderer) comparison = null;
        synchronized (INSTALLED) { INSTALLED.remove(renderer); }
        Graph detached = graph;
        if (detached == null || detached.renderer != renderer) return;
        CameraPaletteHost owningHost = CameraPaletteHost.active();
        if (owningHost != null) owningHost.unbindPreview(detached.session);
        CameraPaletteHost.MAIN.post(() -> {
            Graph currentGraph = graph;
            CameraPaletteHost host = CameraPaletteHost.active();
            if (currentGraph != null && currentGraph.renderer == renderer
                    && currentGraph.session == detached.session && host != null && host.session() == detached.session) {
                host.rendererDetached();
                refresh(false);
            }
        });
    }

    private static final class Draw {
        final Object renderer;
        final CameraPaletteHost host;
        final PreviewRevisions.Session session;
        final PreviewRevisions.Frame<Bitmap> frame;
        final boolean synthetic;
        Installed installed;
        String pendingScript;
        int scriptedPercent;
        boolean nativeApplied;
        boolean nativeObserved;

        Draw(Object renderer, CameraPaletteHost host, PreviewRevisions.Session session,
                PreviewRevisions.Frame<Bitmap> frame, boolean synthetic, Installed installed) {
            this.renderer = renderer;
            this.host = host;
            this.session = session;
            this.frame = frame;
            this.synthetic = synthetic;
            this.installed = installed;
        }

        boolean active() {
            Graph active = graph;
            return host != null && host == CameraPaletteHost.active() && session == host.session()
                    && active != null && renderer == active.renderer && session == active.session;
        }

        boolean valid() {
            return frame != null && active() && host.frame(session) == frame;
        }

        int displayStrength() {
            Graph held = comparison;
            return held != null && renderer == held.renderer && session == held.session
                    ? 0 : frame.request.recipe.strengthPercent;
        }
    }

    private static final class Installed {
        final Bitmap bitmap;
        final Object sdk;
        final long handle;
        PreviewRevisions.Frame<Bitmap> confirmed;

        Installed(Bitmap bitmap, Object sdk, long handle) {
            this.bitmap = bitmap;
            this.sdk = sdk;
            this.handle = handle;
        }

        boolean matches(Object renderer) {
            try { return bindings.sdk.get(renderer) == sdk && bindings.pointer.getLong(sdk) == handle; }
            catch (IllegalAccessException error) { return false; }
        }
    }

    private static final class Graph {
        final Object engine;
        final Object renderer;
        final PreviewRevisions.Session session;
        final boolean synthetic;

        Graph(Object engine, Object renderer, PreviewRevisions.Session session, boolean synthetic) {
            this.engine = engine;
            this.renderer = renderer;
            this.session = session;
            this.synthetic = synthetic;
        }
    }

    private static final class Bindings {
        final ClassLoader loader;
        final Class<?> engineClass;
        final Class<?> rendererClass;
        final Object node;
        final int original;
        final Method instance, renderer, attributes, enabled, render, texture, setBitmap, softFocus, restoreFilter;
        final Field selection, lock, engine, rendererAttributes, token, mistOrdinal, candyMode, reload, sdk, source, pointer;

        Bindings(ClassLoader loader) throws ReflectiveOperationException {
            this.loader = loader;
            Class<?> controller = load("com.xiaomi.camera.effect.EffectController");
            Class<?> filterIds = load("i3.b");
            Class<?> nodes = load("tu.d");
            // Both stock preview engines expose the same frozen node operations through ru.k.
            engineClass = load("ru.k");
            rendererClass = load("Cu.k");
            Class<?> filter = load("Cu.i");
            Class<?> candy = load("com.xiaomi.milab.filtersdk.CandySDK");
            Class<?> stage = load("ru.l");
            node = accessible(nodes, "f").get(null);
            original = accessible(filterIds, "N").getInt(null);
            instance = controller.getDeclaredMethod("s");
            softFocus = controller.getDeclaredMethod("w", int.class);
            restoreFilter = controller.getDeclaredMethod("b", load("ru.k"));
            selection = accessible(controller, "g");
            lock = accessible(controller, "O");
            engine = accessible(controller, "M");
            renderer = engineClass.getDeclaredMethod("E", nodes);
            attributes = engineClass.getDeclaredMethod("t", nodes, Object[].class);
            enabled = engineClass.getDeclaredMethod("o", nodes, boolean.class);
            render = engineClass.getDeclaredMethod("requestRender");
            rendererAttributes = accessible(filter, "G");
            Class<?> filterAttributes = load("vu.d");
            token = accessible(filterAttributes, "b");
            mistOrdinal = accessible(filterAttributes, "o");
            candyMode = accessible(filter, "O");
            reload = accessible(filter, "N");
            sdk = accessible(filter, "K");
            source = accessible(stage, "c");
            texture = source.getType().getMethod("c");
            pointer = accessible(candy, "a");
            setBitmap = candy.getDeclaredMethod("setLutBitmap", long.class, Bitmap.class, int.class);
            setBitmap.setAccessible(true);
        }

        Class<?> load(String name) throws ClassNotFoundException { return Class.forName(name, false, loader); }

        static Field accessible(Class<?> type, String name) throws NoSuchFieldException {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        }

        int selected(Object controller) throws IllegalAccessException {
            synchronized (lock.get(controller)) { return selection.getInt(controller); }
        }

        boolean ownsSynthetic(Object renderer) throws IllegalAccessException {
            Object current = renderer == null ? null : rendererAttributes.get(renderer);
            return current != null && ORIGINAL_NODE.equals(token.get(current));
        }

        int softFocusOrdinal(Object controller, int selection) throws ReflectiveOperationException {
            return ((Enum<?>) softFocus.invoke(controller, selection)).ordinal();
        }

        boolean hasNativeMist(Object attributes) throws IllegalAccessException {
            return isNativeMist(mistOrdinal.getInt(attributes));
        }

        static boolean isNativeMist(int mode) { return mode == 1 || mode == 2; }

        boolean isOriginal(int selection) { return selection == 0 || selection == original; }
    }
}
