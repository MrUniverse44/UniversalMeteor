package me.blueslime.meteor.core.concurrency;

/** A unit of work that can cooperate with cancellation and throw a checked exception. */
@FunctionalInterface
public interface TaskBody<T> {
    T run(CancellationToken cancellation) throws Exception;
}
