package me.blueslime.meteor.platforms.runtime.extensions;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.api.QuiescentScope;
import me.blueslime.meteor.extensions.api.ExtensionSession;
import me.blueslime.meteor.platforms.api.scheduler.*;
import java.time.Duration;
import java.util.Objects;

/**
 * An activation-owned native scheduler scope. Call open during activated(), not start(). The
 * extension gate establishes canonical context before each callback.
 */
public final class ExtensionPlatformScope implements QuiescentScope {
    private final ExtensionSession session;
    private final SchedulerScope delegate;

    private ExtensionPlatformScope(ExtensionSession session, SchedulerScope delegate) {
        this.session = session;
        this.delegate = delegate;
    }

    public static ExtensionPlatformScope open(
        ExtensionSession session,
        PlatformScheduler scheduler
    ) {
        Objects.requireNonNull(session);
        Objects.requireNonNull(scheduler);
        var activation = session.activation();
        var scope = scheduler.openScope(
            activation.extension().child(activation.generation().toString())
        );
        var guarded = new ExtensionPlatformScope(session, scope);
        try {
            return session.adoptScope(guarded);
        } catch (RuntimeException ex) {
            try {
                scope.close();
            } catch (RuntimeException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    public NamespacedKey owner() {
        return delegate.owner();
    }

    public boolean isClosed() {
        return delegate.isClosed();
    }

    @Override
    public int outstanding() {
        return delegate.outstanding();
    }

    public <T> OwnedPlatformWork schedule(
        ExecutionTarget target,
        ScheduleDelay delay,
        ScheduledWork<T> body
    ) {
        Objects.requireNonNull(body);
        return handle(
            delegate.schedule(
                target,
                delay,
                cancellation -> session.invokeManaged(
                    () -> {
                        body.run(cancellation);
                        return null;
                    }
                )
            )
        );
    }

    public <T> OwnedPlatformWork submit(ExecutionTarget target, ScheduledWork<T> body) {
        return schedule(target, ScheduleDelay.immediate(), body);
    }

    public OwnedPlatformWork execute(ExecutionTarget target, Runnable body) {
        Objects.requireNonNull(body);
        return submit(
            target,
            ignored -> {
                body.run();
                return null;
            }
        );
    }

    public OwnedPlatformWork repeat(
        ExecutionTarget target,
        ScheduleDelay delay,
        ScheduleDelay interval,
        ScheduledWork<Void> body
    ) {
        Objects.requireNonNull(body);
        return handle(
            delegate.repeat(
                target,
                delay,
                interval,
                cancellation -> session.invokeManaged(() -> body.run(cancellation))
            )
        );
    }

    public OwnedPlatformWork repeat(
        ExecutionTarget target,
        ScheduleDelay delay,
        ScheduleDelay interval,
        Runnable body
    ) {
        Objects.requireNonNull(body);
        return repeat(
            target,
            delay,
            interval,
            ignored -> {
                body.run();
                return null;
            }
        );
    }

    private static OwnedPlatformWork handle(ScheduledTask<?> task) {
        return new Handle(task);
    }

    private static final class Handle implements OwnedPlatformWork {
        private final long id;
        private final ExecutionTarget target;
        private volatile ScheduledTask<?> current;
        private volatile ScheduledTask.State terminal;

        Handle(ScheduledTask<?> source) {
            id = source.id();
            target = source.target();
            current = source;
            source.result()
                .whenComplete(
                    (value, failure) -> {
                        terminal = source.state();
                        current = null;
                    }
                );
        }

        @Override
        public long id() {
            return id;
        }

        @Override
        public ExecutionTarget target() {
            return target;
        }

        @Override
        public ScheduledTask.State state() {
            var task = current;
            return task == null ? terminal : task.state();
        }

        @Override
        public boolean cancel() {
            var task = current;
            return task != null && task.cancel();
        }
    }

    @Override
    public void shutdown() {
        delegate.shutdown();
    }

    @Override
    public boolean awaitIdle(Duration timeout) throws InterruptedException {
        return delegate.awaitIdle(timeout);
    }

    @Override
    public void close() {
        delegate.close();
    }
}
