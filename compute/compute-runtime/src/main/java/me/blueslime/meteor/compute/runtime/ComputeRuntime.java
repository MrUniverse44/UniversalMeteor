package me.blueslime.meteor.compute.runtime;

import me.blueslime.meteor.compute.api.*;
import me.blueslime.meteor.compute.java.JavaTerrainComputer;
import me.blueslime.meteor.core.concurrency.*;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dedicated bounded platform-thread CPU runtime. Owns its optional engine, not any host scheduler.
 * Shutdown retires physical work before closing native handles. Failed retirement can be retried.
 */
public final class ComputeRuntime implements AutoCloseable {
    public record Outcome(
        String engine,
        boolean fallback,
        TerrainResult result
    ) {
        public Outcome {
            Objects.requireNonNull(engine);
            Objects.requireNonNull(result);
        }
    }

    private final TaskExecutor cpu;
    private final TerrainComputer reference = new JavaTerrainComputer();
    private final TerrainComputer preferred;
    private final AtomicBoolean enginesClosed = new AtomicBoolean();

    public ComputeRuntime(TaskLimits limits) {
        this(limits, Optional.empty());
    }

    /**
     * Transfers ownership of an explicitly-selected, thread-safe optional engine to the runtime.
     */
    public ComputeRuntime(TaskLimits limits, Optional<? extends TerrainComputer> preferred) {
        Objects.requireNonNull(limits);
        if (limits.maxOutstanding() > 256) {
            throw new IllegalArgumentException("At most 256 outstanding compute batches");
        }
        this.preferred = Objects.requireNonNull(preferred).orElse(null);
        this.cpu = TaskExecutor.cpu("meteor-compute", limits);
    }

    public TaskHandle<Outcome> sample(TerrainBatch batch) {
        Objects.requireNonNull(batch);
        return cpu.submit(
            token -> {
                token.checkpoint();
                if (preferred != null) {
                    try {
                        var result = check(batch, preferred.sample(batch));
                        token.checkpoint();
                        return new Outcome(preferred.name(), false, result);
                    } catch (ComputeUnavailableException unavailable) {
                        // Native recoverable failure only. Validation/programming errors are
                        // not hidden.
                        token.checkpoint();
                        var result = reference.sample(batch);
                        token.checkpoint();
                        return new Outcome(reference.name(), true, result);
                    }
                }
                var result = reference.sample(batch);
                token.checkpoint();
                return new Outcome(reference.name(), false, result);
            }
        );
    }

    private static TerrainResult check(TerrainBatch batch, TerrainResult result) {
        if (Objects.requireNonNull(result).batch() != batch) {
            throw new IllegalArgumentException("Engine returned a response for another batch");
        }
        return result;
    }

    public TaskExecutorSnapshot snapshot() {
        return cpu.snapshot();
    }

    public void shutdown() {
        cpu.shutdown();
    }

    @Override
    public void close() {
        cpu
            .close(); // Throws on self-wait or unretired native work. Deliberately leaves
                         // engine alive.
        if (enginesClosed.compareAndSet(false, true) && preferred != null) {
            preferred.close();
        }
    }
}
