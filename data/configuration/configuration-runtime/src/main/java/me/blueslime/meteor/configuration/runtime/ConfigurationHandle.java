package me.blueslime.meteor.configuration.runtime;

import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.EventBus;

import java.io.IOException;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;

import static me.blueslime.meteor.configuration.api.ReloadResult.Status.*;

/**
 * One configuration identity and source. Readers never acquire the mutation lock. A complete
 * validated/compiled candidate is published with one volatile write.
 */
public final class ConfigurationHandle<T> implements AutoCloseable {
    private final NamespacedKey id;
    private final ConfigurationSource source;
    private final ConfigurationDefinition<T> definition;
    private final Clock clock;
    private final EventBus events; // borrowed, optional
    private final ReentrantLock mutation = new ReentrantLock();
    private volatile ConfigurationSnapshot<T> current;
    private boolean closed; // guarded by mutation

    public ConfigurationHandle(
        NamespacedKey id,
        ConfigurationSource source,
        ConfigurationDefinition<T> definition
    ) {
        this(id, source, definition, Clock.systemUTC(), null);
    }

    public ConfigurationHandle(
        NamespacedKey id,
        ConfigurationSource source,
        ConfigurationDefinition<T> definition,
        Clock clock,
        EventBus events
    ) {
        this.id = Objects.requireNonNull(id);
        this.source = Objects.requireNonNull(source);
        this.definition = Objects.requireNonNull(definition);
        this.clock = Objects.requireNonNull(clock);
        this.events = events;
    }

    public NamespacedKey id() {
        return id;
    }

    /**
     * Returns the last committed snapshot, if the configuration has been initialized.
     */
    public Optional<ConfigurationSnapshot<T>> current() {
        return Optional.ofNullable(current);
    }

    public ConfigurationSnapshot<T> snapshot() {
        return current()
            .orElseThrow(() -> new IllegalStateException("No active configuration: " + id));
    }

    /** Create defaults only if no revision exists and the source is genuinely absent. */
    public ReloadResult<T> initialize() {
        return synchronous(ConfigurationChanged.Operation.INITIALIZE, null);
    }

    /**
     * Reads and validates the configuration source. Failed validation leaves the previous
     * valid snapshot available.
     */
    public ReloadResult<T> reload() {
        return synchronous(ConfigurationChanged.Operation.RELOAD, null);
    }

    /** Explicit programmatic save: validation and compilation precede persistent replacement. */
    public ReloadResult<T> replace(DataValue.ObjectValue document) {
        return synchronous(
            ConfigurationChanged.Operation.REPLACE,
            Objects.requireNonNull(document)
        );
    }

    /**
     * Atomically edit the current validated document, compile and persist one complete replacement.
     * The callback is synchronous and must not perform IO or reenter this handle.
     */
    public ReloadResult<T> update(UnaryOperator<DataValue.ObjectValue> editor) {
        Objects.requireNonNull(editor);
        try {
            return perform(ConfigurationChanged.Operation.REPLACE, null, () -> false, editor);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return rejected(
                current,
                new ConfigurationIssue("$", "Configuration operation interrupted")
            );
        }
    }

    /** Runs on the caller's lifecycle-owned task scope, never an unmanaged executor. */
    public TaskHandle<ReloadResult<T>> reloadAsync(TaskScope scope) {
        return Objects.requireNonNull(scope)
            .submit(token -> perform(ConfigurationChanged.Operation.RELOAD, null, token));
    }

    private ReloadResult<T> synchronous(
        ConfigurationChanged.Operation operation,
        DataValue.ObjectValue document
    ) {
        try {
            return perform(operation, document, () -> false);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return rejected(
                current,
                new ConfigurationIssue("$", "Configuration operation interrupted")
            );
        }
    }

    private ReloadResult<T> perform(
        ConfigurationChanged.Operation operation,
        DataValue.ObjectValue document,
        CancellationToken token
    )
        throws InterruptedException {
        return perform(operation, document, token, null);
    }

    private ReloadResult<T> perform(
        ConfigurationChanged.Operation operation,
        DataValue.ObjectValue document,
        CancellationToken token,
        UnaryOperator<DataValue.ObjectValue> editor
    )
        throws InterruptedException {
        // Recursive writes from a codec/compiler/source are not supported. Reads are fine.
        if (mutation.isHeldByCurrentThread()) {
            throw new IllegalStateException("Recursive configuration mutation");
        }
        mutation.lockInterruptibly();
        ReloadResult<T> result;
        try {
            token.checkpoint();
            if (closed) {
                throw new IllegalStateException("Configuration handle is closed");
            }
            var before = current;
            try {
                if (operation == ConfigurationChanged.Operation.REPLACE) {
                    if (editor != null) {
                        if (before == null) {
                            return rejected(
                                null,
                                new ConfigurationIssue(
                                    "$",
                                    "No active configuration to update"
                                )
                            );
                        }
                        document = Objects.requireNonNull(editor.apply(before.values().document()));
                    }
                    var candidate = prepare(document, before);
                    token.checkpoint();
                    source.replace(document);
                    result = commit(candidate, before);
                } else {
                    var read = source.read();
                    if (read.isEmpty()) {
                        if (operation != ConfigurationChanged.Operation.INITIALIZE
                            || before != null) {
                            return rejected(
                                before,
                                new ConfigurationIssue("$", "Configuration source is missing")
                            );
                        }
                        var candidate = prepare(DataValue.object(), null);
                        token.checkpoint();
                        if (source.create(candidate.values().document())) {
                            result = commit(candidate, null);
                        } else {
                            // Another writer initialized first. Validate that exact source, not our
                            // defaults.
                            var winner = source.read();
                            if (winner.isEmpty()) {
                                return rejected(
                                    null,
                                    new ConfigurationIssue(
                                        "$",
                                        "Configuration source disappeared"
                                    )
                                );
                            }
                            candidate = prepare(winner.orElseThrow(), null);
                            token.checkpoint();
                            result = commit(candidate, null);
                        }
                    } else {
                        var candidate = prepare(read.orElseThrow(), before);
                        token.checkpoint();
                        result = commit(candidate, before);
                    }
                }
            } catch (CancellationException e) {
                throw e;
            } catch (ConfigurationValidationException e) {
                result = new ReloadResult<>(REJECTED, Optional.ofNullable(before), e.issues());
            } catch (SerializationException e) {
                result = rejected(
                    before,
                    new ConfigurationIssue(
                        "$",
                        Objects.requireNonNullElse(
                            e.getMessage(),
                            "Invalid serialized configuration"
                        )
                    )
                );
            } catch (IOException | RuntimeException e) {
                result = rejected(
                    before,
                    new ConfigurationIssue(
                        "$",
                        "Configuration operation failed ("
                            + e.getClass().getSimpleName()
                            + ")"
                    )
                );
            }
        } finally {
            mutation.unlock();
        }
        // Event notification is best-effort after commit. Listener failures cannot roll it back.
        // Concurrent notifications may be observed out of order. Consumers compare revision.
        if (result.status() == APPLIED && events != null) {
            try {
                var report = events.publish(
                    new ConfigurationChanged(
                        id,
                        result.active().orElseThrow().revision(),
                        operation
                    )
                );
                if (!report.successful()) {
                    return notificationFailure(result);
                }
            } catch (RuntimeException ex) {
                return notificationFailure(result);
            }
        }
        return result;
    }

    private ConfigurationSnapshot<T> prepare(
        DataValue.ObjectValue input,
        ConfigurationSnapshot<T> before
    ) {
        var values = definition.schema().validate(input);
        if (before != null && before.values().document().equals(values.document())) {
            return before;
        }
        T compiled = definition.compile(values);
        long revision = before == null ? 1L : Math.incrementExact(before.revision());
        return new ConfigurationSnapshot<>(revision, clock.instant(), values, compiled);
    }

    private ReloadResult<T> commit(
        ConfigurationSnapshot<T> candidate,
        ConfigurationSnapshot<T> before
    ) {
        if (candidate == before) {
            return new ReloadResult<>(UNCHANGED, Optional.of(before), List.of());
        }
        current = candidate;
        return new ReloadResult<>(APPLIED, Optional.of(candidate), List.of());
    }

    private ReloadResult<T> rejected(ConfigurationSnapshot<T> before, ConfigurationIssue issue) {
        return new ReloadResult<>(REJECTED, Optional.ofNullable(before), List.of(issue));
    }

    private ReloadResult<T> notificationFailure(ReloadResult<T> result) {
        return new ReloadResult<>(
            APPLIED,
            result.active(),
            List.of(
                new ConfigurationIssue(
                    "$",
                    "Revision applied; change notification did not complete successfully"
                )
            )
        );
    }

    @Override
    public void close() {
        if (mutation.isHeldByCurrentThread()) {
            throw new IllegalStateException("Recursive configuration close");
        }
        mutation.lock();
        try {
            closed = true;
            current = null;
        } finally {
            mutation.unlock();
        }
    }
}
