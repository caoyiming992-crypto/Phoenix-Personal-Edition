package org.phoenixpersonal.gr.capture;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Bundle;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.phoenixpersonal.gr.color.ColorParams;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.color.ColorRecipeStore;
import org.phoenixpersonal.gr.color.ColorRecipes;
import org.phoenixpersonal.gr.color.LensProfile;
import org.phoenixpersonal.gr.nativecapture.CaptureStyle;
import org.phoenixpersonal.gr.palette.PaletteDock;
import org.phoenixpersonal.gr.palette.CameraDiagnostics;
import org.phoenixpersonal.gr.palette.CameraDiagnostics.Stage;

/** One camera activity owns the live look. Accepted shot work owns its frozen Request. */
public final class CameraPaletteHost implements PaletteDock.Host {
    private static final String TAG = "PhoenixPalette";
    static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Executor STORAGE = Executors.newSingleThreadExecutor(r -> new Thread(r, "palette-recipes"));
    private static final Executor ATLAS = Executors.newSingleThreadExecutor(r -> new Thread(r, "palette-atlas"));
    private static final LatestBake<Bake> PREVIEW = new LatestBake<>(ATLAS, CameraPaletteHost::bake);
    private static final Executor PRESET_WORKER = previewHelpers();
    private static Executor previewHelpers() {
        int lanes = Math.min(3, Math.max(1, Runtime.getRuntime().availableProcessors()-1));
        java.util.concurrent.ThreadPoolExecutor pool = new java.util.concurrent.ThreadPoolExecutor(
                lanes, lanes, 8, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(), r -> new Thread(r, "palette-preset"));
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }
    private static final LatestBake<Bake> PRESET = new LatestBake<>(PRESET_WORKER, CameraPaletteHost::bake);
    private static volatile CameraPaletteHost current;
    private static volatile Context application;
    private static volatile boolean captureConsumerAvailable;
    private static volatile int motionOutput;
    private static boolean checkedPrivateAssets; // Confined to STORAGE.

    private final Activity activity;
    private final ClassLoader hostLoader;
    private final boolean temporary;
    private final Context app;
    private final NativeSoftFocus nativeSoftFocus;
    private final PreviewRevisions<Bitmap> revisions = new PreviewRevisions<>();
    // Only the serial preview worker accesses decoded arrays.
    private String lastBaseDigest;
    private int[] lastBase;
    private final Map<String, ColorRecipe> drafts = new HashMap<>();
    private String modeKey = "photo";
    private final Runnable save = this::queueSave;
    private final Runnable primePad = this::primePadInput;
    private volatile PreviewRevisions.Session session;
    private volatile Object module;
    /** Ordinary and Motion Photo copies require independent opt-ins. */
    public enum Route { OFF, STILL, PORTRAIT, MOTION }
    private volatile Route route = Route.OFF;
    private boolean originalSelection;
    private boolean exclusiveFilterPolicy;
    private int modeRole = -1;
    private String modeLens;
    private LensProfile modeLensProfile = LensProfile.UNKNOWN;
    private volatile ColorRecipe recipe = ColorRecipes.original();
    private boolean restored;
    private boolean savePending;
    static final String CATALOG_FILE = "phoenix-palette-recipes.json";
    private ColorRecipeStore store;
    private java.lang.ref.WeakReference<LinearLayout> recipeList;
    private Runnable refreshRecipePage;
    private PaletteDock dock;
    private DocumentExchange cameraDocuments;
    private static boolean documentResultAvailable;
    private static final String CAMERA_CATALOG = "camera-recipes";
    private static final int CAMERA_DOCUMENT = 0x5ac0;
    // Framework lifecycle and document-result callbacks are on the Activity thread. The receipt
    // contains no Activity reference and exists even before the settings/store callback on resume.
    private static final Map<Activity, Integer> recreatedPickers = new WeakHashMap<>();

    public static void restoreDocumentState(Activity camera, Bundle state) {
        CameraLutDocuments.restore(camera, state);
        int code = DocumentExchange.savedRequest(state, CAMERA_CATALOG, CAMERA_DOCUMENT);
        if (code != 0) recreatedPickers.put(camera, code);
    }

    public static void saveDocumentState(Activity camera, Bundle state) {
        CameraLutDocuments.save(camera, state);
        CameraPaletteHost host = current;
        if (host != null && host.activity == camera && host.cameraDocuments != null) host.cameraDocuments.saveState(state);
        else DocumentExchange.saveRequest(state, CAMERA_CATALOG, recreatedPickers.getOrDefault(camera, 0));
    }

    private DocumentExchange cameraDocuments() {
        if (cameraDocuments == null) cameraDocuments = new DocumentExchange(activity, STORAGE,
                CAMERA_CATALOG, CAMERA_DOCUMENT, DocumentExchange.catalog(store), this::reloadDraftsAfterRestore);
        Integer code = recreatedPickers.remove(activity);
        if (code != null) cameraDocuments.adoptRequest(code);
        return cameraDocuments;
    }

    public static void enableDocumentExchange() { documentResultAvailable = true; }

    public static boolean documentResult(Activity activity, int request, int result, android.content.Intent intent) {
        if (CameraLutDocuments.result(activity, request, result, intent, STORAGE)) return true;
        CameraPaletteHost host = current;
        if (host != null && host.activity == activity && host.cameraDocuments != null
                && host.cameraDocuments.result(request, result, intent)) return true;
        Integer owned = recreatedPickers.get(activity);
        if (owned == null || request != owned) return false;
        if (host != null && host.activity == activity && host.store != null)
            return host.cameraDocuments().result(request, result, intent);
        recreatedPickers.remove(activity);
        if (result == Activity.RESULT_OK) Toast.makeText(activity, "相机页面已重建，请在配方库就绪后重新选择备份文档",
                Toast.LENGTH_LONG).show();
        return true;
    }

    private CameraPaletteHost(Activity activity) {
        this(activity, activity.getClassLoader(), false);
    }

    private CameraPaletteHost(Activity activity, ClassLoader hostLoader, boolean temporary) {
        this.temporary = temporary;
        this.activity = activity;
        this.hostLoader = hostLoader;
        app = activity.getApplicationContext();
        nativeSoftFocus = NativeSoftFocus.bind(hostLoader);
        // Start at Original. A locked camera must not open the private catalog.
        if (temporary) {
            restored = true;
            return;
        }
        File file = new File(app.getFilesDir(), CATALOG_FILE);
        STORAGE.execute(() -> {
            ColorRecipeStore opened = null;
            try {
                PersonalLuts luts = new PersonalLuts(app.getFilesDir());
                opened = ColorRecipeStore.open(file, luts);
                if (!checkedPrivateAssets) {
                    checkedPrivateAssets = true;
                    luts.reclaimUnreferenced(opened.referencedLutIds());
                }
            } catch (IOException error) {
                CameraDiagnostics.error(Stage.RECIPE, opened == null ? "store_unavailable" : "reclaim_failed", error);
                Log.w(TAG, opened == null ? "Cannot open palette recipes" : "Could not reclaim unused private LUTs", error);
            }
            ColorRecipeStore result = opened;
            MAIN.post(() -> restore(result));
        });
    }

    public static CameraPaletteHost attach(Activity camera) {
        return attach(camera, false, false, null);
    }

    public static CameraPaletteHost attach(Activity camera, boolean personal, boolean cachedOnly, Consumer<String> refusal) {
        return attach(camera, personal, cachedOnly, refusal, false);
    }

    public static CameraPaletteHost attach(Activity camera, boolean personal, boolean cachedOnly,
                                            Consumer<String> refusal, boolean temporary) {
        if (camera == null || !"com.android.camera".equals(camera.getPackageName())) {
            if (refusal != null) refusal.accept(camera == null ? "activity_missing" : "package_mismatch");
            if (personal && current != null && current.activity == camera) releaseRetainedHost(camera);
            return null;
        }
        if (current != null && current.activity == camera && current.temporary != temporary) detach(camera);
        ClassLoader context = camera.getClassLoader();
        if (personal && current != null && current.activity == camera && current.hostLoader != context) {
            if (refusal != null) refusal.accept(CandyPalettePreview.hostIdentity(context, camera.getClass().getClassLoader()));
            releaseRetainedHost(camera);
            return null;
        }
        // When the normal budget is exhausted, only the already accepted, exact loader can recover.
        // Use the same captured object for the decision and for install.
        if (cachedOnly && !CandyPalettePreview.boundTo(context)) return null;
        if (current != null && current.activity == camera) return current;
        if (current != null) detach(current.activity);
        if (!CandyPalettePreview.install(context,
                refusal == null ? null : camera.getClass().getClassLoader(), refusal)) return null;
        current = personal ? new CameraPaletteHost(camera, context, temporary) : new CameraPaletteHost(camera);
        application = current.app;
        CandyPalettePreview.refresh(false);
        return current;
    }

    private static void releaseRetainedHost(Activity camera) {
        if (current.dock != null) current.dock.unbind();
        detach(camera);
    }

    /** Snapshot for a private-UI policy stop. No binding, probe or retry is performed here. */
    public static String attachmentIdentity(Activity camera) {
        if (!"com.android.camera".equals(camera.getPackageName())) return "package_mismatch";
        return CandyPalettePreview.hostIdentity(camera.getClassLoader(), camera.getClass().getClassLoader());
    }

    public void setDock(PaletteDock value) {
        dock = value;
        refreshDock();
    }

    public static void setMode(Activity camera, Object cameraModule, boolean rearOrdinarySdr,
            int vendorCameraRole, String physicalCameraId) {
        setMode(camera, cameraModule, rearOrdinarySdr, vendorCameraRole, physicalCameraId, LensProfile.UNKNOWN);
    }

    public static void setMode(Activity camera, Object cameraModule, boolean rearOrdinarySdr,
            int vendorCameraRole, String physicalCameraId, LensProfile lensProfile) {
        setMode(camera, cameraModule, rearOrdinarySdr, false, vendorCameraRole, physicalCameraId, lensProfile);
    }

    public static void setMode(Activity camera, Object cameraModule, boolean rearOrdinarySdr, boolean portrait,
            int vendorCameraRole, String physicalCameraId, LensProfile lensProfile) {
        setMode(camera, cameraModule, portrait ? Route.PORTRAIT : rearOrdinarySdr ? Route.STILL : Route.OFF,
                vendorCameraRole, physicalCameraId, lensProfile);
    }

    public static void setMode(Activity camera, Object cameraModule, Route next,
            int vendorCameraRole, String physicalCameraId, LensProfile lensProfile) {
        CameraPaletteHost host = current;
        if (host == null || host.activity != camera) return;
        if (cameraModule == null) next = Route.OFF;
        String mode = next == Route.PORTRAIT ? "portrait" : "photo";
        boolean sourceChanged = host.module != cameraModule || host.modeRole != vendorCameraRole
                || !Objects.equals(host.modeLens, physicalCameraId) || host.modeLensProfile != lensProfile;
        if (sourceChanged || host.route != next) {
            // Motion toggles on the same rear stream share pixels, never a shutter receipt.
            boolean toggle = (host.route == Route.STILL && next == Route.MOTION)
                    || (host.route == Route.MOTION && next == Route.STILL);
            PreviewRevisions.Frame<Bitmap> keep = toggle && !sourceChanged ? host.revisions.latest(host.session) : null;
            host.closeSession();
            if (host.modeLensProfile != lensProfile || !host.modeKey.equals(mode)) {
                host.flushSave();
                host.modeKey = mode;
                host.modeLensProfile = lensProfile;
                host.recipe = host.workingLook();
            }
            host.module = cameraModule;
            host.route = next;
            host.modeRole = vendorCameraRole;
            host.modeLens = physicalCameraId;
            if (keep != null) {
                PreviewRevisions.Session fresh = host.revisions.beginLive(null, physicalCameraId, vendorCameraRole);
                host.revisions.publish(host.revisions.submit(fresh, keep.request.recipe), keep.asset);
                host.session = fresh;
            }
        }
        CandyPalettePreview.refresh(false);
    }

    public static void suspend(Activity camera) {
        CameraPaletteHost host = current;
        if (host == null || host.activity != camera) return;
        host.closeSession();
        host.route = Route.OFF;
        host.module = null;
        host.flushSave();
        CandyPalettePreview.refresh(false);
        host.refreshDock();
    }

    public static void detach(Activity camera) {
        if (current == null || current.activity != camera) return;
        suspend(camera);
        current.dock = null;
        current = null;
        CandyPalettePreview.refresh(false);
    }

    public static void setMotionOutput(int policy) { motionOutput = policy; }

    public static void setCaptureConsumerAvailable(boolean available) {
        captureConsumerAvailable = available;
        MAIN.post(() -> {
            CameraPaletteHost host = current;
            if (host != null) host.refreshDock();
        });
    }

    /** Call at the actual accepted shutter boundary, before asynchronous processing. */
    public static PreviewRevisions.Request freezeAccepted(Object module) {
        CameraPaletteHost host = current;
        if (!captureConsumerAvailable || host == null || host.temporary || host.route != Route.STILL || module != host.module
                || !CandyPalettePreview.nativeOriginal()) return null;
        PreviewRevisions.Session origin = host.session;
        PreviewRevisions.Request request = host.revisions.requested(origin);
        return current == host && host.module == module && host.session == origin
                && request != null && request.session.style == null ? request : null;
    }

    public static boolean ownsSession(Object module, PreviewRevisions.Session origin) {
        return ownsSession(module, origin, Route.STILL);
    }

    public static boolean ownsSession(Object module, PreviewRevisions.Session origin, Route expected) {
        CameraPaletteHost host = current;
        return host != null && host.route == expected && origin != null
                && (!host.temporary || (expected == Route.MOTION && host.motionDirect()))
                && host.module == module && host.session == origin;
    }

    /** Scoped Addon path. Comparison temporarily changes display strength, never the accepted main look. */
    public static PreviewRevisions.Request freezeBoundForCopy(Object module) {
        return freezeBoundForCopy(module, false);
    }

    public static PreviewRevisions.Request freezeBoundForCopy(Object module, boolean motion) {
        CameraPaletteHost host = current;
        Route expected = motion ? Route.MOTION : Route.STILL;
        if (host == null || !(motion ? host.motionCopyEnabled() : !host.temporary && captureConsumerAvailable)
                || host.route != expected || host.module != module || !CandyPalettePreview.nativeOriginal()) return null;
        PreviewRevisions.Session origin = host.session;
        if (origin == null || origin.style != null) return null;
        PreviewRevisions.Frame<Bitmap> frame = host.revisions.latest(origin);
        PreviewRevisions.Shutter shot = host.revisions.atShutter(origin,
                frame != null && CandyPalettePreview.hasBoundFrame(host, frame) ? frame.request : null);
        if (shot == null || !ownsSession(module, origin, expected)) return null;
        long accepted = shot.accepted == null ? -1 : shot.accepted.revision;
        CameraDiagnostics.record(Stage.SHUTTER, accepted < 0 ? "unconfirmed" : "accepted",
                CameraDiagnostics.revision(shot.requested.revision), CameraDiagnostics.revision(shot.readyRevision),
                CameraDiagnostics.revision(shot.boundRevision), CameraDiagnostics.revision(accepted));
        if (shot.requested.dynamic && shot.accepted == null) {
            Context context = application;
            if (context != null) MAIN.post(() -> Toast.makeText(context,
                    "取景调色尚未确认，本次仅保存原图", Toast.LENGTH_SHORT).show());
        }
        return shot.accepted;
    }

    public static void captureUnavailable(PreviewRevisions.Request request, String reason) {
        if (request == null || !request.dynamic) return;
        CameraDiagnostics.record(Stage.COPY,"skipped",CameraDiagnostics.revision(request.revision));
        Log.w(TAG, "Capture look revision " + request.revision + " skipped: " + reason);
        Context context = application;
        if (context != null) MAIN.post(() -> Toast.makeText(context,
                "此照片已保留原厂效果，个人调色未应用", Toast.LENGTH_SHORT).show());
    }

    public static InputStream openAtlas(Context camera, ColorRecipe recipe) throws IOException {
        if (PersonalLuts.personal(recipe.baseLutId)) return new PersonalLuts(camera.getFilesDir()).open(recipe);
        String path = ColorRecipes.atlasPath(recipe.baseLutId);
        if (path == null || !Objects.equals(recipe.baseLutSha256, ColorRecipes.presetAssetSha256(recipe.baseLutId))) {
            throw new IOException("Unsupported palette atlas " + recipe.baseLutId);
        }
        InputStream resource = CameraPaletteHost.class.getClassLoader().getResourceAsStream("assets/" + path);
        if (resource != null) return resource;
        CaptureStyle style = CaptureStyle.fromId(recipe.baseLutId);
        if (style == null) throw new IOException("Missing bundled palette atlas " + recipe.baseLutId);
        int raw = camera.getResources().getIdentifier(style.token(), "raw", camera.getPackageName());
        if (raw == 0) throw new IOException("Missing palette atlas " + style.id());
        return camera.getResources().openRawResource(raw);
    }

    static CameraPaletteHost active() { return current; }

    public void setExclusiveFilterPolicy(boolean enabled) {
        exclusiveFilterPolicy = enabled;
    }

    void onNativeSelection(boolean original) {
        // Yield to the OEM filter immediately. Preserve the edited preset as its own draft,
        // but returning the OEM selector to Original must not resurrect that earlier choice.
        if (exclusiveFilterPolicy && route != Route.OFF && !original && restored && activeLook()) {
            flushSave();
            recipe = ColorRecipes.original().withLensProfile(modeLensProfile.id);
            drafts.put(draftKey(modeLensProfile, null), recipe);
            scheduleSave();
        }
        originalSelection = original;
        syncSession();
    }

    void rendererDetached() {
        closeSession();
        syncSession();
        refreshDock();
    }

    private void restore(ColorRecipeStore opened) {
        if (current != this) return;
        store = opened;
        recipe = workingLook();
        restored = true;
        syncSession();
        CandyPalettePreview.refresh(false);
    }

    private ColorRecipe workingLook() {
        ColorRecipe stored = draft(null);
        if (stored != null && (stored.baseLutId == null || (PersonalLuts.personal(stored.baseLutId)
                && stored.baseLutId.substring(4).equals(stored.baseLutSha256)) || Objects.equals(stored.baseLutSha256,
                ColorRecipes.presetAssetSha256(stored.baseLutId)))) {
            return stored.withLensProfile(modeLensProfile.id);
        }
        return ColorRecipes.original().withLensProfile(modeLensProfile.id);
    }

    private String draftKey(LensProfile lens, String style) {
        return modeKey + "/" + lens.id + "/" + (style == null ? "@active" : style);
    }

    private ColorRecipe draft(String style) {
        ColorRecipe cached = drafts.get(draftKey(modeLensProfile, style));
        if (cached != null) return cached;
        ColorRecipe generic = drafts.get(draftKey(LensProfile.UNKNOWN, style));
        if (store == null) return generic;
        if (!exclusiveFilterPolicy && style == null) return store.workingLook(modeLensProfile, generic);
        ColorRecipe saved = store.workingLook(modeKey, modeLensProfile, style, generic);
        return saved == null ? generic : saved;
    }

    void reloadDraftsAfterRestore() {
        if (current != this) return;
        drafts.clear();
        closeSession();
        recipe = workingLook();
        CandyPalettePreview.refresh(false);
    }

    private void syncSession() {
        boolean enabled = route != Route.OFF && restored && originalSelection;
        if (!enabled) {
            closeSession();
        } else if (session == null) {
            PreviewRevisions.Session origin = revisions.beginLive(null, modeLens, modeRole);
            submit(origin, recipe);
            session = origin;
        }
    }

    private void closeSession() {
        PreviewRevisions.Session origin = session;
        session = null;
        if (origin != null) {
            MAIN.removeCallbacks(primePad);
            revisions.close(origin);
        }
    }

    private boolean submit(PreviewRevisions.Session origin, ColorRecipe look) {
        PreviewRevisions.Request request = revisions.submit(origin, look);
        if (!request.dynamic || revisions.latest(origin) != null) return true;
        (request.recipe.params.isNeutral() ? PRESET : PREVIEW).submit(new Bake(this, request));
        return false;
    }

    PreviewRevisions.Session session() { return session; }

    PreviewRevisions.Frame<Bitmap> frame(PreviewRevisions.Session origin) {
        return revisions.forLivePreview(origin);
    }

    void unbindPreview(PreviewRevisions.Session origin) { revisions.unbound(origin); }

    void acknowledge(PreviewRevisions.Session origin, PreviewRevisions.Frame<Bitmap> frame, boolean succeeded) {
        if (succeeded) {
            if (!revisions.bound(origin, frame)) return;
        } else {
            if (!revisions.failLive(frame.request)) return;
            Log.w(TAG, "CandySDK rejected revision " + frame.request.revision);
        }
        MAIN.post(() -> {
            if (current == this && origin == session) {
                if (!succeeded) CandyPalettePreview.refresh(false);
                else if (frame.request.recipe.params.isNeutral() && dock != null) {
                    MAIN.removeCallbacks(primePad);
                    MAIN.postDelayed(primePad, 120);
                }
                // Failure refreshed the whole graph above. A binding only changes values.
                if (succeeded && dock != null) dock.syncValues();
            }
        });
    }

    // When the user settles on a preset, move only the recipe-independent conversion off the first drag.
    private void primePadInput() {
        if (dock == null || !dock.previewSwipeEnabled()) return;
        PreviewRevisions.Frame<Bitmap> preset = revisions.latest(session);
        if (preset == null || !preset.request.recipe.params.isNeutral() || revisions.livePreparing(session)) return;
        ATLAS.execute(() -> {
            String digest = preset.request.recipe.baseLutSha256;
            if (revisions.latest(preset.request.session) == preset && PaletteAtlas.needsInput(digest))
                PaletteAtlas.prepareInput(digest, PreviewExperiment.copyPixels(preset.asset), PRESET_WORKER);
        });
    }

    @Override public ColorParams params() { return recipe.params; }
    @Override public int strength() { return recipe.strengthPercent; }
    @Override public boolean comparisonSupported() { return CandyPalettePreview.comparisonSupported(this); }
    @Override public boolean showOriginalComparison(boolean held) { return CandyPalettePreview.showOriginal(this, held); }
    @Override public boolean previewSupported() {
        return session != null && CandyPalettePreview.hasGraph();
    }
    @Override public boolean preparing() {
        return revisions.livePreparing(session);
    }

    @Override public boolean previewUnavailable() {
        return revisions.liveFailed(session);
    }
    @Override public boolean temporarySession() { return temporary; }
    @Override public boolean motionCopyEnabled() { return temporary ? motionDirect() : motionOutput != 0; }
    @Override public boolean motionDirect() { return motionOutput >= 3; }
    @Override public boolean motionPreview() { return route == Route.MOTION; }
    @Override public boolean captureReady() {
        PreviewRevisions.Session origin = session;
        return !temporary && route == Route.STILL && captureConsumerAvailable && origin != null && origin.style == null;
    }
    @Override public boolean activeLook() {
        return recipe.strengthPercent > 0 && (recipe.baseLutId != null || !recipe.params.isNeutral());
    }
    @Override public String baseStyleName() {
        ColorRecipe style = ColorRecipes.preset(recipe.baseLutId);
        return style != null ? style.name : recipe.baseLutId == null ? "原图" : recipe.name;
    }

    @Override public String styleId() { return recipe.baseLutId; }

    @Override public boolean chooseStyle(String id) {
        ColorRecipe next = id == null ? ColorRecipes.original() : ColorRecipes.preset(id);
        if (next == null) return false;
        ColorRecipe look = recipe;
        if (next.id.equals(look.id)) return select(look);
        ColorRecipe saved = exclusiveFilterPolicy && id != null ? draft(id) : null;
        if (saved == null || !next.id.equals(saved.id) || !Objects.equals(saved.baseLutId, next.baseLutId)
                || !Objects.equals(saved.baseLutSha256, next.baseLutSha256)) saved = next.withSpaceEffects(look.spaceEffects);
        flushSave();
        return select(saved);
    }

    @Override public boolean resetStyle() { return select(recipe.resetAdjustments()); }

    @Override public int texture() {
        return nativeSoftControl() == null ? -1 : CandyPalettePreview.nativeTexture();
    }

    @Override public boolean chooseTexture(int value) {
        if (value < 0 || value > 2) return false;
        ViewGroup control = nativeSoftControl();
        if (control == null) return false;
        int previous = CandyPalettePreview.nativeTexture();
        if (previous < 0) return false;
        if (previous == value) return true;
        try {
            // The child's own OEM click passes the camera's input guard and calls the original Bridge listener.
            View child = control.getChildAt(value);
            if (!child.isEnabled() || !child.isShown() || !child.performClick() || CandyPalettePreview.nativeTexture() != value) return false;
            refreshDock();
            return true;
        } catch (RuntimeException error) {
            Log.w(TAG, "Native soft focus could not be selected", error);
            return false;
        }
    }

    @Override public ViewGroup nativeSoftControl() {
        return current == this && session != null && nativeSoftFocus != null ? nativeSoftFocus.attached(activity) : null;
    }

    @Override public boolean publish(ColorParams params, int strength) {
        return select(recipe.withParams(params).withStrength(strength));
    }

    private boolean select(ColorRecipe look) {
        PreviewRevisions.Session origin = session;
        if (current != this || origin == null) return false;
        look = look.withLensProfile(modeLensProfile.id);
        if (recipe.equals(look)) return true;
        recipe = look;
        drafts.put(draftKey(modeLensProfile, null), look);
        String slot = look.baseLutId == null ? "original" : look.baseLutId;
        if (slot.equals(look.id)) drafts.put(draftKey(modeLensProfile, slot), look);
        // Strength and passthrough can render now. A pending new atlas requests its frame after publication.
        if (submit(origin, recipe)) CandyPalettePreview.refresh(false);
        else if (dock != null) dock.syncValues();
        scheduleSave();
        return true;
    }

    private static void bake(Bake work) {
        CameraPaletteHost host = work.host;
        PreviewRevisions.Request request = host.revisions.liveBakeTarget(work.request);
        if (request == null) return;
        boolean preset = request.recipe.params.isNeutral();
        if (preset != work.request.recipe.params.isNeutral()) return; // The other worker owns the new request.
        try {
            ColorRecipe recipe = request.recipe;
            Bitmap atlas;
            if (preset) {
                try (InputStream input = openAtlas(host.app, recipe)) {
                    atlas = PreviewExperiment.verifiedBitmap(input, recipe.baseLutSha256);
                }
            } else {
                atlas = PaletteAtlas.preparePreview(recipe, () -> host.previewBase(request), PRESET_WORKER).bitmap();
            }
            if (!host.revisions.publishLive(request, atlas)) {
                atlas.recycle();
                return;
            }
        } catch (IOException | RuntimeException error) {
            if (!host.revisions.failLive(request)) return;
            Log.w(TAG, "Cannot prepare palette revision " + request.revision, error);
            CameraDiagnostics.error(Stage.RECIPE,"prepare_failed",error,CameraDiagnostics.revision(request.revision));
        }
        MAIN.post(() -> {
            if (current == host && request.session == host.session) {
                CandyPalettePreview.refresh(false);
            }
        });
    }

    private int[] previewBase(PreviewRevisions.Request request) throws IOException {
        ColorRecipe recipe = request.recipe;
        if (recipe.baseLutSha256.equals(lastBaseDigest)) return lastBase;
        Bitmap verified = revisions.verifiedPreset(request);
        if (verified != null) {
            lastBase = PreviewExperiment.copyPixels(verified);
        } else {
            try (InputStream input = openAtlas(app, recipe)) {
                lastBase = PreviewExperiment.verifiedBase(input, recipe.baseLutSha256);
            }
        }
        lastBaseDigest = recipe.baseLutSha256;
        return lastBase;
    }

    private static final class Bake {
        final CameraPaletteHost host;
        final PreviewRevisions.Request request;
        Bake(CameraPaletteHost host, PreviewRevisions.Request request) {
            this.host = host;
            this.request = request;
        }
    }

    void refreshDock() {
        if (dock != null) dock.refresh();
    }

    private void scheduleSave() {
        if (temporary) return;
        savePending = true;
        MAIN.removeCallbacks(save);
        MAIN.postDelayed(save, 220);
    }

    private void flushSave() {
        MAIN.removeCallbacks(save);
        if (savePending) queueSave();
    }

    private void queueSave() {
        savePending = false;
        ColorRecipeStore destination = store;
        if (destination == null) return;
        ColorRecipe look = recipe;
        LensProfile profile = modeLensProfile;
        String mode = modeKey;
        boolean separateModes = exclusiveFilterPolicy;
        STORAGE.execute(() -> {
            try {
                if (separateModes) destination.saveWorkingLook(mode, profile, look);
                else destination.saveWorkingLook(profile, look);
            } catch (IOException error) {
                Log.w(TAG, "Cannot save the current palette", error);
                CameraDiagnostics.error(Stage.RECIPE,"save_failed",error);
                MAIN.post(() -> { if (current == this) toast("个人调色未保存"); });
            }
        });
    }

    @Override public boolean hasRecipes() { return store != null; }

    @Override public View recipes(Context context, Runnable refresh) {
        ScrollView scroll = new ScrollView(context);
        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        populate(list, refresh);
        return scroll;
    }

    static void updatedLutCatalog(Activity source, ColorRecipeStore result, boolean restored) {
        MAIN.post(() -> {
            CameraPaletteHost host = current;
            if (host == null || host.activity != source) return;
            host.store = result;
            if (restored) host.reloadDraftsAfterRestore();
            LinearLayout list = host.recipeList == null ? null : host.recipeList.get();
            if (list != null && list.isAttachedToWindow()) host.populate(list, host.refreshRecipePage);
        });
    }

    private void populate(LinearLayout list, Runnable refresh) {
        recipeList = new java.lang.ref.WeakReference<>(list);
        refreshRecipePage = refresh;
        list.removeAllViews();
        if (documentResultAvailable) {
            cameraDocuments();
            addButton(list, "导入个人 LUT · sRGB CUBE", () -> CameraLutDocuments.choose(activity,CameraLutDocuments.CUBE));
            addButton(list, "导入个人 LUT · 512×512 sRGB PNG", () -> CameraLutDocuments.choose(activity,CameraLutDocuments.IMPORT));
            addButton(list, "备份配方和个人 LUT · ZIP", () -> { flushSave(); CameraLutDocuments.choose(activity,CameraLutDocuments.BACKUP); });
            addButton(list, "恢复配方和个人 LUT · ZIP", () -> { flushSave(); CameraLutDocuments.choose(activity,CameraLutDocuments.RESTORE); });
            addButton(list, "备份相机配方与各镜头草稿", () -> { flushSave(); cameraDocuments.choose(false); });
            addButton(list, "从备份恢复相机配方与草稿", () -> { flushSave(); cameraDocuments.choose(true); });
        }
        String[] quality = {"跟随全局设置", "快速", "均衡", "极致"};
        addButton(list, "本配方 JPEG 副本画质 · " + quality[recipe.copyQualityPreference + 1], () ->
                new AlertDialog.Builder(activity).setTitle("个人副本已启用时使用")
                    .setSingleChoiceItems(quality, recipe.copyQualityPreference + 1, (dialog, choice) -> {
                        dialog.dismiss();
                        if (select(recipe.withCopyQuality(choice - 1))) populate(list, refresh);
                    }).setNegativeButton(android.R.string.cancel,null).show());
        addButton(list, "保存当前配方", () -> promptRecipeName(list, refresh));
        addButton(list, "整理配方列表", () -> CatalogOrganizer.open(activity, store, STORAGE,
                () -> { if (current == this) populate(list, refresh); }));
        addButton(list, "原图", () -> {
            if (select(ColorRecipes.original())) refresh.run();
        });
        ColorRecipe natural = ColorRecipes.naturalSdr();
        addButton(list, natural.name, () -> {
            if (select(natural)) refresh.run();
        });
        for (ColorRecipe look : store.listedRecipes(true)) {
            addButton(list, CatalogOrganizer.label(store,look), () -> {
                if (select(look)) refresh.run();
            });
        }
    }

    private static void addButton(LinearLayout list, String label, Runnable click) {
        Button button = new Button(list.getContext());
        button.setText(label);
        button.setOnClickListener(view -> click.run());
        list.addView(button);
    }

    private void promptRecipeName(LinearLayout list, Runnable refresh) {
        EditText name = new EditText(activity);
        name.setSingleLine(true);
        new AlertDialog.Builder(activity).setTitle("保存当前配方").setView(name)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> saveRecipe(name.getText().toString(), list, refresh))
                .show();
    }

    private void saveRecipe(String name, LinearLayout list, Runnable refresh) {
        ColorRecipeStore destination = store;
        ColorRecipe look = recipe;
        STORAGE.execute(() -> {
            try {
                destination.saveCurrent(name, look);
                MAIN.post(() -> { if (current == this) populate(list, refresh); });
            } catch (IOException | IllegalArgumentException error) {
                Log.w(TAG, "Cannot save palette recipe", error);
                CameraDiagnostics.error(Stage.RECIPE,"save_failed",error);
                MAIN.post(() -> { if (current == this) toast("配方未保存"); });
            }
        });
    }

    private void toast(String text) {
        Toast.makeText(app, text, Toast.LENGTH_SHORT).show();
    }

    /** Locates the frozen Bridge's attached switch through the Camera's own view hierarchy. */
    private static final class NativeSoftFocus {
        private static final Integer PANEL_TAG = 0x50485346;
        private static final String HANDLER = "com.prometheus.camera.rev.SoftFocusPanel$10";
        private final Class<?> control;
        private final Field listener;

        private NativeSoftFocus(Class<?> control, Field listener) {
            this.control = control;
            this.listener = listener;
        }

        static NativeSoftFocus bind(ClassLoader loader) {
            try {
                Class<?> control = Class.forName("com.android.camera.ui.TopAlertSlideSwitchButton", false, loader);
                Field listener = control.getField("t");
                return "Z4.c".equals(listener.getType().getName()) ? new NativeSoftFocus(control, listener) : null;
            } catch (ReflectiveOperationException | LinkageError error) {
                Log.w(TAG, "Frozen soft-focus switch unavailable", error);
                return null;
            }
        }

        ViewGroup attached(Activity activity) {
            View content = activity.findViewById(android.R.id.content);
            View candidate = content == null ? null : content.findViewWithTag(PANEL_TAG);
            if (candidate == null || candidate.getClass() != control || !candidate.isAttachedToWindow()
                    || !candidate.isShown()) return null;
            ViewGroup panel = (ViewGroup) candidate;
            if (panel.getChildCount() != 3) return null;
            try {
                Object callback = listener.get(panel);
                if (callback == null || !Proxy.isProxyClass(callback.getClass())
                        || !HANDLER.equals(Proxy.getInvocationHandler(callback).getClass().getName())) return null;
            } catch (IllegalAccessException error) {
                Log.w(TAG, "Could not read the original soft-focus listener", error);
                return null;
            }
            for (int index = 0; index < 3; index++) {
                View child = panel.getChildAt(index);
                if (!Integer.toString(index).equals(child.getTag()) || !child.hasOnClickListeners()) return null;
            }
            return panel;
        }
    }
}
