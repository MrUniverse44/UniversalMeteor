package me.blueslime.meteor.hytale.core;

import com.hypixel.hytale.server.core.universe.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.*;

/**
 * Entity affinity for a currently connected PlayerRef only. Never rebind a queued task to a
 * reconnect or moved world.
 */
final class HytaleEntityDispatch implements SchedulerDispatch {
    record Bound(
        Object identity,
        UUID world
    ) {
        Bound {
            Objects.requireNonNull(identity);
            Objects.requireNonNull(world);
        }
    }

    private final Function<UUID, Bound> lookup;
    private final HytaleDispatch worlds;

    HytaleEntityDispatch(Supplier<Universe> universe, HytaleDispatch worlds) {
        this(
            id -> {
                var u = universe.get();
                var ref = u == null ? null : u.getPlayer(id);
                if (ref == null || ref.getReference() == null) {
                    return null;
                }
                var world = ref.getWorldUuid();
                return world == null ? null : new Bound(ref, world);
            },
            worlds
        );
        Objects.requireNonNull(universe);
    }

    HytaleEntityDispatch(Function<UUID, Bound> lookup, HytaleDispatch worlds) {
        this.lookup = Objects.requireNonNull(lookup);
        this.worlds = Objects.requireNonNull(worlds);
    }

    public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
        return target instanceof ExecutionTarget.Entity && delay.isZero();
    }

    public boolean isOn(ExecutionTarget target) {
        if (!(target instanceof ExecutionTarget.Entity(var id))) {
            return false;
        }
        var current = lookup.apply(id);
        return current != null && worlds.isOn(HytaleCore.worldTarget(current.world()));
    }

    public Ticket dispatch(
        ExecutionTarget target,
        ScheduleDelay delay,
        Runnable run,
        Consumer<Throwable> reject
    ) {
        if (!supports(target, delay)) {
            throw new UnsupportedOperationException(
                "Hytale player affinity supports immediate execution only"
            );
        }
        var id = ((ExecutionTarget.Entity) target).id();
        var original = lookup.apply(id);
        if (original == null) {
            throw new RejectedExecutionException("Player world unavailable");
        }
        return worlds.dispatch(
            HytaleCore.worldTarget(original.world()),
            delay,
            () -> {
                var current = lookup.apply(id);
                if (current == null
                    || current.identity() != original.identity()
                    || !current.world().equals(original.world())) {
                    reject.accept(
                        new RejectedExecutionException("Player session/world changed")
                    );
                    return;
                }
                run.run();
            },
            reject
        );
    }

    public void close() {} // World dispatch owns its timer. RoutingSchedulerDispatch closes it
                           // separately.
}
