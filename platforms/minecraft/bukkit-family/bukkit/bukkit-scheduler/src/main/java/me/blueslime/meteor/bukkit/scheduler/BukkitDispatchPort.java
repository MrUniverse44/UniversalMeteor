package me.blueslime.meteor.bukkit.scheduler;

import me.blueslime.meteor.platforms.api.scheduler.*;

/** Narrow native port. Deterministic fixtures can verify the scheduling policy without a server. */
public interface BukkitDispatchPort {
    boolean primaryThread();

    boolean enabled();

    boolean available(ExecutionTarget target);

    SchedulerDispatch.Ticket enqueue(long ticks, Runnable work);
}
