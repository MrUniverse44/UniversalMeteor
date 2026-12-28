package me.blueslime.meteor.standalone.events;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StandaloneEventsTest {
    record Ping() implements AsyncEvent {}

    static final NamespacedKey OWNER = NamespacedKey.parse("test:events");

    @Test
    void synchronousAndAsyncPublicationShareOneBus() throws Exception {
        try (var events = new StandaloneEvents();
            var worker = TaskExecutor.io("events", TaskLimits.of(2, 4));
            var scope = worker.openScope(OWNER)) {
            var count = new AtomicInteger();
            var subscription = events.subscribe(Ping.class, OWNER, event -> count.incrementAndGet());
            assertTrue(events.publish(new Ping()).successful());
            assertTrue(
                events.publishAsync(new Ping(), scope)
                    .await(Duration.ofSeconds(3))
                    .orThrow()
                    .successful()
            );
            assertEquals(2, count.get());
            subscription.close();
            events.publish(new Ping());
            assertEquals(2, count.get());
        }
    }

    @Test
    void activeEventPreventsRetirementAndLatePublicationDenied() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var events = new StandaloneEvents();
        events.subscribe(
            Ping.class,
            OWNER,
            event -> {
                entered.countDown();
                release.await();
            }
        );
        var t = Thread.ofPlatform().start(() -> events.publish(new Ping()));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            events.shutdown();
            assertFalse(events.awaitIdle(Duration.ofMillis(10)));
            assertThrows(IllegalStateException.class, events::close);
            assertThrows(RejectedExecutionException.class, () -> events.publish(new Ping()));
            assertThrows(
                RejectedExecutionException.class,
                () -> events.subscribe(Ping.class, OWNER, p -> {})
            );
        } finally {
            release.countDown();
            t.join(3000);
            assertTrue(events.awaitIdle(Duration.ofSeconds(3)));
            events.close();
        }
        assertTrue(events.integrationBus().isClosed());
    }
}
