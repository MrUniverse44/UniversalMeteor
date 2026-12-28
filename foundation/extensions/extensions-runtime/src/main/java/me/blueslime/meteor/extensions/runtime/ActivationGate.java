package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.time.Deadline;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

/** Admission and callback accounting share one monitor. No user code runs under it. */
final class ActivationGate {
    private enum State {
        STAGING,
        ACTIVE,
        SEALED
    }

    private State state = State.STAGING;
    private int callbacks;
    private final ThreadLocal<Integer> local = new ThreadLocal<>();
    private static final ThreadLocal<Integer> ALL = new ThreadLocal<>();

    static boolean inRuntimeCallback() {
        return ALL.get() != null;
    }

    void requireCallback() {
        if (local.get() == null) {
            throw new IllegalStateException("Outside owned extension callback");
        }
    }

    synchronized void open() {
        if (state != State.STAGING) {
            throw new IllegalStateException("Activation gate not staging");
        }
        state = State.ACTIVE;
    }

    synchronized void requireActive() {
        if (state != State.ACTIVE) {
            throw new IllegalStateException("Activation does not admit work");
        }
    }

    synchronized void requireRegistration() {
        if (state == State.SEALED) {
            throw new IllegalStateException("Activation sealed");
        }
    }

    synchronized void seal() {
        state = State.SEALED;
    }

    synchronized int callbacks() {
        return callbacks;
    }

    <T> T invoke(Callable<T> work, T skipped) throws Exception {
        synchronized (this) {
            if (state != State.ACTIVE) {
                return skipped;
            }
            callbacks++;
        }
        try {
            return hook(work);
        } finally {
            synchronized (this) {
                callbacks--;
                notifyAll();
            }
        }
    }

    /** Lifecycle invocation is serialized by the runtime, before or after admission. */
    <T> T hook(Callable<T> work) throws Exception {
        Integer prior = local.get(), all = ALL.get();
        local.set(prior == null ? 1 : prior + 1);
        ALL.set(all == null ? 1 : all + 1);
        try {
            return work.call();
        } finally {
            if (prior == null) {
                local.remove();
            } else {
                local.set(prior);
            }
            if (all == null) {
                ALL.remove();
            } else {
                ALL.set(all);
            }
        }
    }

    synchronized boolean awaitIdle(Deadline deadline) throws InterruptedException {
        while (callbacks != 0) {
            long remaining = deadline.remainingNanos();
            if (remaining == 0) {
                return false;
            }
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return true;
    }
}
