package me.blueslime.meteor.proxy.common;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.locks.*;

/**
 * An async native listener gate. Sealing prevents new callback entry and drains accepted callbacks.
 */
public final class ProxyCallbackGate {
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private final ThreadLocal<Integer> depth = new ThreadLocal<>();
    private boolean sealed;
    private int active;

    public boolean dispatch(Runnable callback) {
        Objects.requireNonNull(callback);
        lock.lock();
        try {
            if (sealed) {
                return false;
            }
            active++;
        } finally {
            lock.unlock();
        }
        Integer prior = depth.get();
        depth.set(prior == null ? 1 : prior + 1);
        try {
            callback.run();
            return true;
        } finally {
            if (prior == null) {
                depth.remove();
            } else {
                depth.set(prior);
            }
            lock.lock();
            try {
                active--;
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    public void seal() {
        lock.lock();
        try {
            sealed = true;
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    public boolean awaitIdle(Duration timeout) throws InterruptedException {
        Objects.requireNonNull(timeout);
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("Negative timeout");
        }
        if (depth.get() != null) {
            throw new IllegalStateException("Cannot join native event callback from itself");
        }
        long nanos = timeout.toNanos();
        lock.lockInterruptibly();
        try {
            while (active != 0) {
                if (nanos <= 0) {
                    return false;
                }
                nanos = changed.awaitNanos(nanos);
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    public int outstanding() {
        lock.lock();
        try {
            return active;
        } finally {
            lock.unlock();
        }
    }
}
