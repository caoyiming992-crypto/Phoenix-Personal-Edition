package org.phoenixpersonal.gr.capture;

/** Owns one normal shutter dispatch and its exact pre-publication JPEG task. */
public final class AcceptedStill {
    public static final class Dispatch {
        final Dispatch parent;
        final Object camera;
        final Object parameters;
        final PreviewRevisions.Request look;
        boolean claimed;

        Dispatch(Dispatch parent, Object camera, Object parameters, PreviewRevisions.Request look) {
            this.parent = parent;
            this.camera = camera;
            this.parameters = parameters;
            this.look = look;
        }
    }

    public static final class Ticket {
        final PreviewRevisions.Request look;
        private Object task;
        private boolean consumed;
        private boolean grading;
        private boolean earlyPublished;
        private volatile boolean originalInput;

        private Ticket(PreviewRevisions.Request look) {
            this.look = look;
        }

        synchronized void bind(Object task) {
            if (!consumed && this.task == null && task != null) this.task = task;
        }

        synchronized boolean consume(Object task) {
            if (consumed || this.task == null || this.task != task) return false;
            consumed = true;
            this.task = null;
            return true;
        }

        void confirmOriginal(long nativeSnapshot, int originalId) {
            originalInput = (int) (nativeSnapshot >>> 32) == originalId;
        }

        boolean originalInput() {
            return originalInput;
        }

        synchronized boolean earlySave(boolean recovery) {
            if (grading && !recovery) return false;
            earlyPublished = true;
            return true;
        }

        synchronized boolean beginGrading() {
            if (earlyPublished) return false;
            grading = true;
            return true;
        }

        synchronized boolean canReplace() {
            return !earlyPublished;
        }

        synchronized void releaseGrading() {
            grading = false;
        }
    }

    private final ThreadLocal<Dispatch> current = new ThreadLocal<>();

    Dispatch begin(Object camera, Object parameters, PreviewRevisions.Request look) {
        Dispatch dispatch = new Dispatch(current.get(), camera, parameters, look);
        current.set(dispatch);
        return dispatch;
    }

    Ticket take(Object camera, Object parameters) {
        Dispatch dispatch = current.get();
        if (dispatch == null || dispatch.look == null || dispatch.claimed
                || parameters == null || dispatch.parameters != parameters || dispatch.camera != camera) return null;
        dispatch.claimed = true;
        return new Ticket(dispatch.look);
    }

    void end(Dispatch dispatch) {
        if (dispatch.parent == null) current.remove();
        else current.set(dispatch.parent);
    }
}
