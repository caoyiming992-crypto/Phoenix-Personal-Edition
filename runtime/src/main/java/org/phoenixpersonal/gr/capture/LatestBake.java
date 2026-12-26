package org.phoenixpersonal.gr.capture;

import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** One active bake and one replaceable waiting request. */
final class LatestBake<T> {
    private final Executor executor;
    private final Consumer<T> bake;
    private T waiting;
    private boolean running;

    LatestBake(Executor executor, Consumer<T> bake) {
        this.executor = executor;
        this.bake = bake;
    }

    void submit(T request) {
        synchronized (this) {
            waiting = request;
            if (running) return;
            running = true;
        }
        executor.execute(this::drain);
    }

    private void drain() {
        while (true) {
            T request;
            synchronized (this) {
                request = waiting;
                waiting = null;
                if (request == null) {
                    running = false;
                    return;
                }
            }
            bake.accept(request);
        }
    }
}
