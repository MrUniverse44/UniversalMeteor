package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.events.Event;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** A canonical host service + event exposed to dynamically compiled fixture JARs. */
public final class RuntimeProbe {
    public interface Value {
        String value();
    }

    public record Ping() implements Event {}

    public final List<String> calls = new CopyOnWriteArrayList<>();
    public final CountDownLatch entered = new CountDownLatch(1);
    public final CountDownLatch release = new CountDownLatch(1);
    public final AtomicReference<Path> directory = new AtomicReference<>();
    public volatile me.blueslime.meteor.extensions.api.ManagedWork managedWork;
    public volatile me.blueslime.meteor.core.events.Subscription subscription;
    public volatile Runnable admin = () -> {};

    public void add(String message) {
        calls.add(message);
    }

    public void block() {
        entered.countDown();
        boolean done = false;
        while (!done) {
            try {
                done = release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                /* simulate an interrupted but non-retired job */
            }
        }
    }
}
