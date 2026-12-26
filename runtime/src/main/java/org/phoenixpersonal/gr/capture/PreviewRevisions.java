package org.phoenixpersonal.gr.capture;

import java.util.LinkedHashMap;
import java.util.Objects;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.nativecapture.CaptureStyle;

/** Coordinates immutable look requests, CPU completion and GL binding. */
public final class PreviewRevisions<T> {
    public enum Decision {
        NATIVE_PASSTHROUGH, PREPARING, PREVIEW_UNAVAILABLE, CAPTURE_INTERFACE_BLOCKED, CAPTURE_READY
    }

    public static final class Session {
        public final CaptureStyle style;
        public final String physicalLensId;
        public final int vendorCameraRole;
        public final String domain = "SDR_DISPLAY_SRGB";
        private final boolean live;

        private Session(CaptureStyle style, String physicalLensId, int vendorCameraRole, boolean live) {
            this.style = style;
            this.physicalLensId = physicalLensId;
            this.vendorCameraRole = vendorCameraRole;
            this.live = live;
        }
    }

    public static final class Request {
        public final Session session;
        public final long revision;
        public final ColorRecipe recipe;
        public final boolean dynamic;
        private final long liveRun;

        private Request(Session session, long revision, ColorRecipe recipe, long liveRun) {
            this.session = session;
            this.revision = revision;
            this.recipe = recipe;
            this.liveRun = liveRun;
            this.dynamic = recipe.strengthPercent != 0
                    && (!recipe.params.isNeutral() || (session.live && recipe.baseLutId != null));
        }
    }

    public static final class Frame<T> {
        public final Request request;
        public final T asset;

        private Frame(Request request, T asset) {
            this.request = request;
            this.asset = asset;
        }
    }

    private long revision;
    private static final int RETAINED_STYLES = 4;
    private final LinkedHashMap<String, Frame<T>> recent = new LinkedHashMap<>(RETAINED_STYLES, .75f, true);
    private Session session;
    private Request requested;
    private Frame<T> ready;
    private Frame<T> intermediate;
    private Frame<T> bound;
    private boolean failed;

    public synchronized Session begin(CaptureStyle style, String physicalLensId) {
        return begin(new Session(Objects.requireNonNull(style), physicalLensId, -1, false));
    }

    public synchronized Session beginLive(CaptureStyle style, String physicalLensId, int vendorCameraRole) {
        return begin(new Session(style, physicalLensId, vendorCameraRole, true));
    }

    private Session begin(Session value) {
        session = value;
        clear();
        return session;
    }

    public synchronized void close(Session origin) {
        if (session != origin) return;
        session = null;
        clear();
    }

    private void clear() {
        requested = null;
        ready = null;
        intermediate = null;
        bound = null;
        failed = false;
        recent.clear();
    }

    public synchronized Request submit(Session origin, ColorRecipe recipe) {
        if (origin == null || session != origin) return null;
        if (!origin.live && !origin.style.id().equals(recipe.baseLutId)) {
            throw new IllegalArgumentException("Recipe must use the active PE02-R1 base atlas");
        }
        long sequence = ++revision;
        boolean continues = origin.live && requested != null && requested.dynamic
                && sameBase(requested.recipe, recipe);
        requested = new Request(origin, sequence, recipe, continues ? requested.liveRun : sequence);
        if (!continues || !requested.dynamic) intermediate = null;
        else if (ready != null) intermediate = ready;
        ready = null;
        failed = false;
        if (origin.live && requested.dynamic) {
            Frame<T> exact = exactLiveAtlas(recipe);
            if (exact != null) publish(requested, exact.asset);
        }
        if (!requested.dynamic) bound = null;
        return requested;
    }

    private static boolean sameAtlas(ColorRecipe first, ColorRecipe second) {
        return sameBase(first, second) && first.params.equals(second.params);
    }

    private static boolean sameBase(ColorRecipe first, ColorRecipe second) {
        return Objects.equals(first.baseLutId, second.baseLutId)
                && Objects.equals(first.baseLutSha256, second.baseLutSha256);
    }

    private Frame<T> exactLiveAtlas(ColorRecipe recipe) {
        if (intermediate != null && sameAtlas(intermediate.request.recipe, recipe)) return intermediate;
        Frame<T> cached = recent.get(recipe.baseLutId);
        return cached != null && sameAtlas(cached.request.recipe, recipe) ? cached : null;
    }

    public synchronized Request requested(Session origin) {
        return origin == session ? requested : null;
    }

    /** One shutter-time observation. Binding is the strongest locally observed preview stage. */
    public static final class Shutter {
        public final Request requested, accepted;
        public final long readyRevision, boundRevision;
        private Shutter(Request requested, Request accepted, long ready, long bound) {
            this.requested = requested;
            this.accepted = accepted;
            this.readyRevision = ready;
            this.boundRevision = bound;
        }
    }

    public synchronized Shutter atShutter(Session origin, Request rendererRequest) {
        if (origin == null || session != origin || requested == null) return null;
        Request accepted = rendererRequest == requested && requested.dynamic && !failed && bound != null
                && bound == ready && bound.request == requested ? requested : null;
        return new Shutter(requested, accepted, ready == null ? -1 : ready.request.revision,
                bound != null && rendererRequest == bound.request ? bound.request.revision : -1);
    }

    public synchronized Frame<T> forLivePreview(Session origin) {
        if (origin != session || requested == null || !requested.dynamic || failed) return null;
        if (ready != null) return ready;
        return intermediate != null ? intermediate : bound;
    }

    public synchronized boolean livePreparing(Session origin) {
        return origin == session && requested != null && requested.dynamic && !failed
                && (bound == null || bound.request != requested);
    }

    public synchronized boolean liveFailed(Session origin) {
        return origin == session && requested != null && requested.dynamic && failed;
    }

    public synchronized boolean publish(Request request, T atlas) {
        if (requested != request || !request.dynamic || ready != null || failed) return false;
        ready = new Frame<>(request, Objects.requireNonNull(atlas));
        intermediate = null;
        if (request.session.live) {
            // Keep only the latest complete atlas per style. Candy can still hold an evicted bitmap.
            recent.put(request.recipe.baseLutId, ready);
            if (recent.size() > RETAINED_STYLES) recent.remove(recent.keySet().iterator().next());
        }
        return true;
    }

    synchronized Request liveBakeTarget(Request queued) {
        // Once an in-flight bake supplies the latest mix, a queued strength-only edit has no work left.
        return pendingLiveAtlas(queued) ? requested : null;
    }

    synchronized boolean publishLive(Request baked, T atlas) {
        if (!pendingLiveAtlas(baked)) return false;
        if (sameAtlas(baked.recipe, requested.recipe)) return publish(requested, atlas);
        if (intermediate != null && intermediate.request.revision >= baked.revision) return false;
        // Preview may advance through a completed drag sample. Shutter acceptance only sees ready.
        intermediate = new Frame<>(baked, Objects.requireNonNull(atlas));
        return true;
    }

    private boolean pendingLiveAtlas(Request work) {
        return requested != null && requested.dynamic && !failed && ready == null
                && work.session == session && work.liveRun == requested.liveRun;
    }

    public synchronized void fail(Request request) {
        if (requested != request) return;
        if (ready != null && request.session.live) recent.remove(request.recipe.baseLutId);
        ready = null;
        intermediate = null;
        bound = null;
        failed = true;
    }

    synchronized boolean failLive(Request attempt) {
        if (attempt == requested || pendingLiveAtlas(attempt) && sameAtlas(attempt.recipe, requested.recipe)) {
            fail(requested);
        } else if (intermediate != null && intermediate.request == attempt) {
            intermediate = null;
        } else {
            return false;
        }
        return true;
    }

    public synchronized Frame<T> latest(Session origin) {
        return session == origin ? ready : null;
    }

    synchronized T verifiedPreset(Request request) {
        if (request.session != session) return null;
        Frame<T> previous = recent.get(request.recipe.baseLutId);
        return previous != null && previous.request.recipe.params.isNeutral()
                && sameBase(previous.request.recipe, request.recipe) ? previous.asset : null;
    }

    public synchronized Frame<T> forPreview(Session origin, int nativeDegree) {
        if (origin != session || requested == null || failed || !requested.dynamic
                || nativeDegree != requested.recipe.strengthPercent) return null;
        if (ready != null) return ready;
        // While a newer bake is pending, keep the already-bound frame in the same context.
        return bound != null && bound.request.recipe.strengthPercent == nativeDegree ? bound : null;
    }

    public synchronized boolean canBind(Session origin, T atlas) {
        if (origin != session || requested == null) return false;
        Frame<T> frame = forPreview(origin, requested.recipe.strengthPercent);
        return frame != null && frame.asset == atlas;
    }

    public synchronized boolean bound(Session origin, Frame<T> frame) {
        if (origin != session || frame == null || frame != ready || bound == frame) return false;
        bound = frame;
        return true;
    }

    public synchronized void unbound(Session origin) {
        if (origin == session) bound = null;
    }

    public synchronized Decision decision(Session origin, int nativeId, int nativeDegree) {
        return decision(origin, nativeId, nativeDegree, false);
    }

    public synchronized Decision decision(Session origin, int nativeId, int nativeDegree, boolean captureAvailable) {
        if (origin != session || requested == null) return Decision.NATIVE_PASSTHROUGH;
        if ((origin.style != null && nativeId != origin.style.effectId())
                || nativeDegree != requested.recipe.strengthPercent) {
            return Decision.PREPARING;
        }
        if (!requested.dynamic) return Decision.NATIVE_PASSTHROUGH;
        if (failed) return Decision.PREVIEW_UNAVAILABLE;
        if (bound == null || bound.request != requested) return Decision.PREPARING;
        return captureAvailable ? Decision.CAPTURE_READY : Decision.CAPTURE_INTERFACE_BLOCKED;
    }
}
