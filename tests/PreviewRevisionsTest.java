package org.phoenixpersonal.gr.capture;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import javax.imageio.ImageIO;
import org.phoenixpersonal.gr.color.ColorRecipes;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.color.ColorRecipeStore;
import org.phoenixpersonal.gr.color.LutCompiler;
import org.phoenixpersonal.gr.nativecapture.CaptureStyle;

public final class PreviewRevisionsTest {
    private static final CaptureStyle GR = CaptureStyle.GR3_POS;
    private static final ColorRecipe BASE = ColorRecipes.preset(GR.id());
    private static final ColorRecipe A = BASE.withParams(BASE.params.withPad(0.3f, -0.4f));
    private static final ColorRecipe B = BASE.withParams(BASE.params.withPad(-0.7f, 0.3f));

    public static void main(String[] args) throws IOException {
        PreviewRevisions<String> state = new PreviewRevisions<>();
        PreviewRevisions.Session session = state.begin(GR, "rear-A");

        PreviewRevisions.Request a = state.submit(session, A);
        check(state.publish(a, "atlas-A"), "first ready resource");
        PreviewRevisions.Frame<String> frameA = state.latest(session);
        check(state.decision(session, GR.effectId(), A.strengthPercent)
                == PreviewRevisions.Decision.PREPARING, "CPU ready does not acknowledge GL");
        check(state.bound(session, frameA), "GL acknowledgement A");
        blocked(state, session, A, "visible A cannot start unsupported capture");

        PreviewRevisions.Request b = state.submit(session, B);
        check(state.decision(session, GR.effectId(), B.strengthPercent)
                == PreviewRevisions.Decision.PREPARING, "drag then immediate shutter");
        check(state.forPreview(session, B.strengthPercent) == frameA, "prior same-context frame can stay visible while baking");
        check(state.forPreview(session, 25) == null, "wrong native degree cannot retain an old frame");
        check(!state.publish(a, "late-A"), "old worker result ignored");
        check(!state.bound(session, frameA), "old GL acknowledgement ignored");
        check(state.publish(b, "atlas-B"), "latest worker result accepted");
        PreviewRevisions.Frame<String> frameB = state.latest(session);
        check(state.canBind(session, frameB.asset) && !state.canBind(session, frameA.asset),
                "renderer setup boundary validates the selected asset");
        check(state.bound(session, frameB), "GL acknowledgement B");
        blocked(state, session, B, "visible B cannot start unsupported capture");
        check(frameA.request.recipe == A && frameA.asset.equals("atlas-A"), "A is immutable after B");
        check(frameB.request.recipe == B && frameB.asset.equals("atlas-B"), "B has its own asset");
        state.fail(b);
        check(state.decision(session, GR.effectId(), B.strengthPercent)
                == PreviewRevisions.Decision.PREVIEW_UNAVAILABLE, "a failed native bind is never acknowledged");

        PreviewRevisions.Request zero = state.submit(session, B.withStrength(0));
        check(!zero.dynamic && state.latest(session) == null, "zero strength is a native passthrough");
        check(!state.canBind(session, frameB.asset), "zero strength expires the pending native bind");
        check(state.decision(session, GR.effectId(), B.strengthPercent)
                == PreviewRevisions.Decision.PREPARING, "cannot report zero until native degree matches");
        check(state.decision(session, GR.effectId(), 0)
                == PreviewRevisions.Decision.NATIVE_PASSTHROUGH, "zero degree confirmed");
        PreviewRevisions.Request full = state.submit(session, B.withStrength(100));
        check(full.dynamic && state.publish(full, "atlas-full"), "100% keeps original strength semantics");

        PreviewRevisions.Session newLens = state.begin(GR, "rear-B");
        check(!state.publish(full, "old-lens"), "old lens worker expired");
        check(state.latest(session) == null && state.latest(newLens) == null, "no cross-lens frame");
        check(newLens.physicalLensId.equals("rear-B"), "lens is part of session");
        try {
            state.submit(newLens, ColorRecipes.preset(CaptureStyle.GR4_NEG.id()));
            throw new AssertionError("accepts a recipe for a different base");
        } catch (IllegalArgumentException expected) {
            // Native token and recipe must refer to the same base atlas.
        }
        PreviewRevisions.Request cancelled = state.submit(newLens, A);
        state.close(session);
        check(state.publish(cancelled, "new-lens"), "old close cannot affect current session");
        state.close(newLens);
        check(!state.publish(cancelled, "cancelled"), "mode/cancel invalidates work");
        check(state.decision(newLens, GR.effectId(), A.strengthPercent)
                == PreviewRevisions.Decision.NATIVE_PASSTHROUGH, "closed experiment delegates to stock");
        runRealBakeQueue(new File(args[0]));
        runLiveRevisions();
        runInFlightStyleOwnership();
        reopenStore(new File(args[1]).toPath());
        System.out.println("PASS preview latest-wins, GL acknowledgement, native match, 0/100%, lens change, cancel, G5 gate");
    }

    private static void runInFlightStyleOwnership() {
        PreviewRevisions<String> state = new PreviewRevisions<>();
        PreviewRevisions.Session session = state.beginLive(null, "main", 7);
        PreviewRevisions.Request first = state.submit(session, A);
        check(state.liveBakeTarget(first) == first, "start the actual first request");
        PreviewRevisions.Request second = state.submit(session, B);
        check(state.publishLive(first, "intermediate"), "finished same-style sample can advance the preview");
        check(state.latest(session) == null && state.forLivePreview(session).request == first,
                "intermediate is display-only even if Candy sees it");
        check(!state.bound(session, state.forLivePreview(session)) && state.atShutter(session, first).accepted == null,
                "intermediate cannot be acknowledged for JPEG");
        check(state.liveBakeTarget(second) == second, "latest XY still needs an exact bake");
        PreviewRevisions.Request mix = state.submit(session, B.withStrength(42));
        check(state.publishLive(second, "last-gr3"), "strength-only changes accept the completed unmixed atlas");
        check(state.latest(session).request == mix && state.liveBakeTarget(mix) == null, "same bake delivers the new mix");
        ColorRecipe alternate = ColorRecipes.preset(CaptureStyle.GR4_NEG.id());
        PreviewRevisions.Request other = state.submit(session, alternate);
        PreviewRevisions.Request back = state.submit(session, mix.recipe);
        check(state.latest(session).request == back && state.latest(session).asset.equals("last-gr3"),
                "switching back reuses the exact atlas under a new request");
        check(!state.publishLive(other, "wrong style"), "late alternate look cannot replace the selection");
        check(!state.failLive(other), "a late SDK or worker failure cannot erase the selected look");
        PreviewRevisions.Request beforeZero = state.submit(session, A);
        state.submit(session, A.withStrength(0));
        state.submit(session, A.withStrength(75));
        check(!state.publishLive(beforeZero, "before-zero"), "a bake cannot cross the zero-strength boundary");
        PreviewRevisions.Session lens = state.beginLive(null, "tele", 8);
        state.submit(lens, mix.recipe);
        check(state.latest(lens) == null && !state.publishLive(back, "old lens"), "session and cache reset at lens change");
        System.out.println("PASS intermediate never confirms a shutter; mix reuse, style switch, stale failure, zero and lens isolation");
    }

    private static void runLiveRevisions() {
        PreviewRevisions<String> state = new PreviewRevisions<>();
        PreviewRevisions.Session original = state.beginLive(null, null, 7);
        check(!state.submit(original, ColorRecipes.original()).dynamic, "neutral original bypasses Candy");
        PreviewRevisions.Request first = state.submit(original, BASE);
        check(first.dynamic && state.publish(first, "gr-base"), "native original accepts explicit GR base");
        check(state.livePreparing(original), "published atlas awaits GL delivery");
        check(state.bound(original, state.latest(original)), "bound original plus GR");
        check(state.decision(original, 0, BASE.strengthPercent, true) == PreviewRevisions.Decision.CAPTURE_READY,
                "only registered capture route can report ready");
        PreviewRevisions.Request amount = state.submit(original, BASE.withStrength(50));
        check(state.latest(original).request == amount && state.latest(original).asset.equals("gr-base"),
                "strength-only edit reuses unmixed atlas");
        check(state.bound(original, state.latest(original)), "same atlas accepts its new mix revision");
        PreviewRevisions.Request shutterB = state.submit(original, B);
        check(state.requested(original) == shutterB && state.livePreparing(original), "freeze accepted B while pending");
        PreviewRevisions.Request previewC = state.submit(original, A);
        check(!state.publish(shutterB, "late-preview-B"), "preview B displaced by C");
        check(shutterB.recipe == B && shutterB.session.vendorCameraRole == 7 && shutterB.session.physicalLensId == null,
                "accepted B still owns the exact recipe and lens context");
        check(state.publish(previewC, "atlas-C"), "latest preview wins");
        state.fail(previewC);
        check(state.forLivePreview(original) == null && !state.livePreparing(original), "one rejected upload falls back");
        state.beginLive(GR, null, 8);
        check(!state.publish(previewC, "old-session"), "old GL/CPU state cannot reenter new session");
        System.out.println("PASS live original/GR route, stable capability, strength reuse, accepted B identity, failed upload");
    }

    private static void reopenStore(Path directory) throws IOException {
        File file = directory.resolve("palette-probe.json").toFile();
        ColorRecipeStore original = ColorRecipeStore.open(file);
        original.saveWorkingLook(B.withStrength(50));
        ColorRecipe saved = original.saveCurrent("Saved GR test", B.withStrength(50));
        ColorRecipeStore reopened = ColorRecipeStore.open(file);
        check(reopened.workingLook().equals(B.withStrength(50)) && reopened.get(saved.id).equals(saved),
                "app-private store roundtrip preserves complete palette recipe");
        System.out.println("PASS reopened stored recipe and strength");
    }

    private static void runRealBakeQueue(File atlas) throws IOException {
        PreviewRevisions<int[]> state = new PreviewRevisions<>();
        PreviewRevisions.Session session = state.begin(GR, null);
        ArrayDeque<Runnable> executor = new ArrayDeque<>();
        ArrayList<Long> baked = new ArrayList<>();
        PreviewRevisions.Request first = state.submit(session, A);
        BufferedImage source = ImageIO.read(atlas);
        check(source != null && source.getWidth() == 512 && source.getHeight() == 512, "actual PE02 base");
        int[] base = source.getRGB(0, 0, 512, 512, null, 0, 512);
        long[] bakeMillis = new long[1];
        LatestBake<PreviewRevisions.Request> worker = new LatestBake<>(executor::addLast, request -> {
            baked.add(request.revision);
            long start = System.nanoTime();
            int[] output = LutCompiler.bake64(request.recipe.params, base);
            bakeMillis[0] = (System.nanoTime() - start) / 1_000_000;
            state.publish(request, output);
        });
        worker.submit(first);
        worker.submit(state.submit(session, B));
        PreviewRevisions.Request newest = state.submit(session, A.withStrength(100));
        worker.submit(newest);
        check(executor.size() == 1, "bounded posted runner while dragging");
        executor.removeFirst().run();
        PreviewRevisions.Frame<int[]> frame = state.latest(session);
        check(baked.equals(Arrays.asList(newest.revision)) && frame.request == newest,
                "only latest queued drag baked through actual color compiler");
        check(frame.asset.length == 512 * 512 && !Arrays.equals(frame.asset, base), "actual atlas pixels changed");
        check(Arrays.equals(frame.asset, LutCompiler.bake64(A.params, base)), "native strength not baked twice");
        System.out.println("Host one cold 64-cube bake from PE02 GR3 Pos atlas: " + bakeMillis[0]
                + " ms CPU wall time (without decode, upload, or Android rendering)");
    }

    private static void blocked(PreviewRevisions<String> state, PreviewRevisions.Session session,
            ColorRecipe recipe, String message) {
        check(state.decision(session, GR.effectId(), recipe.strengthPercent)
                == PreviewRevisions.Decision.CAPTURE_INTERFACE_BLOCKED, message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
