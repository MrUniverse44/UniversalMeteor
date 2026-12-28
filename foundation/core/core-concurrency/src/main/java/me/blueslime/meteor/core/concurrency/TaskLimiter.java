package me.blueslime.meteor.core.concurrency;

import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/** A non-blocking capacity gate. Hold a permit until the actual protected work is finished. */
public final class TaskLimiter {
    private final int capacity;
    private final Semaphore semaphore;

    public TaskLimiter(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.capacity = capacity;
        this.semaphore = new Semaphore(capacity);
    }

    public int capacity() {
        return capacity;
    }

    public int available() {
        return semaphore.availablePermits();
    }

    public Optional<Permit> tryAcquire() {
        return semaphore.tryAcquire() ? Optional.of(new Permit(semaphore)) : Optional.empty();
    }

    /** Release exactly once even when close is called concurrently. */
    public static final class Permit implements AutoCloseable {
        private final Semaphore semaphore;
        private final AtomicBoolean released = new AtomicBoolean();

        private Permit(Semaphore semaphore) {
            this.semaphore = semaphore;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                semaphore.release();
            }
        }
    }
}
