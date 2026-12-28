package me.blueslime.meteor.bukkit.ui;

import me.blueslime.meteor.actions.animation.Animation;
import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.platforms.api.scheduler.ScheduledTask;
import org.bukkit.entity.Player;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/** Animation cursors use native tick scheduling, never sleep on native threads. */
public final class TickAnimations implements AutoCloseable {
    private final Set<Runner<?>> active = ConcurrentHashMap.newKeySet();
    private boolean closed;
    private final BukkitExecution execution;

    public TickAnimations(BukkitExecution execution) {
        this.execution = Objects.requireNonNull(execution);
    }

    public synchronized <T> Handle play(
        ActionContext context,
        Animation<T> animation,
        BiConsumer<Player, T> sink
    ) {
        if (closed || active.size() >= 4096) {
            throw new RejectedExecutionException("Animation capacity or closed");
        }
        var runner = new Runner<>(context, animation, sink);
        active.add(runner);
        try {
            runner.schedule(0);
            return runner;
        } catch (RuntimeException e) {
            runner.close();
            throw e;
        }
    }

    public interface Handle extends AutoCloseable {
        boolean active();

        @Override
        void close();
    }

    @Override
    public synchronized void close() {
        closed = true;
        for (var runner : List.copyOf(active)) {
            runner.close();
        }
    }

    private final class Runner<T> implements Handle {
        private final ActionContext context;
        private Animation.Cursor cursor;
        private final Animation<T> animation;
        private final BiConsumer<Player, T> sink;
        private final AtomicBoolean running = new AtomicBoolean(true);
        private ScheduledTask<?> task;
        private long generation;

        Runner(ActionContext context, Animation<T> animation, BiConsumer<Player, T> sink) {
            this.context = Objects.requireNonNull(context);
            this.animation = Objects.requireNonNull(animation);
            cursor = Animation.Cursor.start();
            this.sink = Objects.requireNonNull(sink);
        }

        synchronized void schedule(long ticks) {
            if (!running.get()) {
                return;
            }
            long epoch = ++generation;
            var next = execution.later(
                context,
                ticks,
                p -> {
                    if (!running.get()) {
                        return null;
                    }
                    var frame = animation.frames().get(cursor.index());
                    sink.accept(p, frame.value());
                    cursor = animation.advance(cursor);
                    if (!cursor.finished()) {
                        schedule(frame.ticks());
                    } else {
                        finish();
                    }
                    return null;
                }
            );
            if (generation == epoch) {
                task = next;
                if (!running.get()) {
                    next.cancel();
                }
            }
            next.result()
                .whenComplete(
                    (r, e) -> {
                        if (e != null) {
                            finish();
                        }
                    }
                );
        }

        private void finish() {
            running.set(false);
            TickAnimations.this.active.remove(this);
        }

        @Override
        public boolean active() {
            return running.get();
        }

        @Override
        public synchronized void close() {
            finish();
            if (task != null) {
                task.cancel();
            }
        }
    }
}
