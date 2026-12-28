package me.blueslime.meteor.minecraft.status.runtime;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Bound native ping callbacks to the feature's lifetime. No I/O in callback. */
public final class PingGate {
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private volatile boolean sealed;

    public void run(Runnable action) {
        if (sealed) {
            return;
        }
        var read = lock.readLock();
        read.lock();
        try {
            if (!sealed) {
                action.run();
            }
        } finally {
            read.unlock();
        }
    }

    public void seal() {
        sealed = true;
    }

    public boolean drain(Duration timeout) throws InterruptedException {
        if (lock.getReadHoldCount() != 0) {
            throw new IllegalStateException("Cannot drain inside ping");
        }
        var write = lock.writeLock();
        if (!write.tryLock(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
            return false;
        }
        try {
            return true;
        } finally {
            write.unlock();
        }
    }
}
