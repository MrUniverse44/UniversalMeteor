package me.blueslime.meteor.velocity.scheduler;

import me.blueslime.meteor.platforms.api.scheduler.SchedulerDispatch;
import java.time.Duration;

@FunctionalInterface
public interface VelocityDispatchPort {
    SchedulerDispatch.Ticket enqueue(Duration delay, Runnable work);
}
