package me.blueslime.meteor.standalone.events;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.*;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.locks.*;

/**
 * Host publication gate over a single Core EventBus. The raw bus is only for trusted subsystem
 * composition (Platform, Configuration, ExtensionRuntime). Those subsystems own their own callback
 * accounting. Public host publish() is physically drainable.
 */
public final class StandaloneEvents implements AutoCloseable {
    private final EventBus bus;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition idle = lock.newCondition();
    private final ThreadLocal<Integer> depth = new ThreadLocal<>();
    private boolean sealed, closed;
    private int active;

    public StandaloneEvents(EventErrorHandler errors) {
        bus = new EventBus(Objects.requireNonNull(errors));
    }

    public StandaloneEvents() {
        this(EventErrorHandler.reportOnly());
    }

    /** Borrowed integration bus. Never close it from an adapter or feature. */
    public EventBus integrationBus() {
        return bus;
    }

    public <E extends Event> Subscription subscribe(
        Class<E> type,
        NamespacedKey owner,
        EventListener<? super E> listener
    ) {
        lock.lock();
        try {
            if (sealed) {
                throw new RejectedExecutionException("Standalone event admission sealed");
            }
            return bus.subscribe(type, owner, listener);
        } finally {
            lock.unlock();
        }
    }

    public DispatchReport publish(Event event) {
        lock.lock();
        try {
            if (sealed) {
                throw new RejectedExecutionException("Standalone event admission sealed");
            }
            active++;
        } finally {
            lock.unlock();
        }
        Integer previous = depth.get();
        depth.set(previous == null ? 1 : previous + 1);
        try {
            return bus.publish(event);
        } finally {
            if (previous == null) {
                depth.remove();
            } else {
                depth.set(previous);
            }
            lock.lock();
            try {
                active--;
                idle.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    /** Caller owns the task scope. Actual listener entry remains gated by this facade. */
    public TaskHandle<DispatchReport> publishAsync(AsyncEvent event, TaskScope scope) {
        Objects.requireNonNull(event);
        Objects.requireNonNull(scope);
        lock.lock();
        try {
            if (sealed) {
                throw new RejectedExecutionException("Standalone event admission sealed");
            }
        } finally {
            lock.unlock();
        }
        return scope.submit(
            token -> {
                token.checkpoint();
                return publish(event);
            }
        );
    }

    public void shutdown() {
        lock.lock();
        try {
            sealed = true;
            idle.signalAll();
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
            throw new IllegalStateException("Cannot join event dispatcher from its callback");
        }
        long remaining = timeout.toNanos();
        lock.lockInterruptibly();
        try {
            while (active != 0) {
                if (remaining <= 0) {
                    return false;
                }
                remaining = idle.awaitNanos(remaining);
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

    @Override
    public void close() {
        lock.lock();
        try {
            sealed = true;
            if (active != 0) {
                throw new IllegalStateException("Standalone event callbacks still active");
            }
            if (!closed) {
                bus.close();
                closed = true;
            }
        } finally {
            lock.unlock();
        }
    }
}
