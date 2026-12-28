package me.blueslime.meteor.minecraft.transfer.queue;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.transfer.api.*;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static me.blueslime.meteor.minecraft.transfer.api.TransferService.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class TransferQueueTest {
    private static final NamespacedKey OWNER = NamespacedKey.parse("test:queue");
    private static final TransferRequest.Target LOBBY = new TransferRequest.Backend(
        new ServerId(NamespacedKey.parse("test:lobby"))
    );
    private static final TransferRequest.Target GAME = new TransferRequest.Backend(
        new ServerId(NamespacedKey.parse("test:game"))
    );
    private static final TransferQueue.Limits LIMITS = new TransferQueue.Limits(
        8,
        4,
        4,
        2,
        2,
        Duration.ofMillis(5),
        Duration.ofMillis(50)
    );
    private static final TransferQueue.Policy DEFAULT = new TransferQueue.Policy(
        10,
        Duration.ofMillis(100),
        Duration.ofMillis(30),
        Duration.ofSeconds(3),
        3,
        Set.of(BUSY)
    );

    record Fixtures(
        TaskExecutor executor,
        TimerScheduler timers,
        Map<PlayerId, PlayerSnapshot> players
    )
        implements AutoCloseable {
        static Fixtures create() {
            var io = TaskExecutor.io("queue-test", TaskLimits.of(4, 32));
            return new Fixtures(
                io,
                new TimerScheduler(
                    "queue-test",
                    io,
                    new TimerLimits(16, Duration.ofSeconds(2))
                ),
                new ConcurrentHashMap<>()
            );
        }

        PlayerDirectory directory() {
            return () -> new PlayerDirectory.View(0, players);
        }

        PlayerId join() {
            var id = new PlayerId(UUID.randomUUID());
            reconnect(id);
            return id;
        }

        void reconnect(PlayerId id) {
            players.put(
                id,
                new PlayerSnapshot(
                    id,
                    UUID.randomUUID(),
                    "Player",
                    Optional.empty(),
                    Optional.empty(),
                    Locale.ROOT,
                    Instant.now()
                )
            );
        }

        TransferQueue queue(TransferService adapter, TransferQueue.Policy policy) {
            return new TransferQueue(adapter, directory(), timers, OWNER, LIMITS, t -> policy);
        }

        @Override
        public void close() {
            timers.close();
            executor.close();
        }
    }

    private static TransferService.Status result(TransferQueue.Ticket ticket) throws Exception {
        return ticket.result().toCompletableFuture().get(4, TimeUnit.SECONDS).status();
    }

    @Test
    void toggleReplacementDelayAndCapacity() throws Exception {
        try (var f = Fixtures.create();
            var queue = f.queue(
                request -> CompletableFuture.completedStage(
                    TransferService.Result.of(REQUESTED)
                ),
                DEFAULT
            )) {
            var player = f.join();
            var first = queue.enqueue(new TransferRequest(player, LOBBY), Duration.ofMillis(500));
            assertEquals(TransferQueue.Admission.JOINED, first.admission());
            assertEquals(1, first.ticket().snapshot().position());
            var duplicate = queue.enqueue(new TransferRequest(player, LOBBY), Duration.ZERO);
            assertEquals(BUSY, result(duplicate.ticket()));
            var replaced = queue.enqueueOrToggle(
                new TransferRequest(player, GAME),
                Duration.ofMillis(500)
            );
            assertEquals(TransferQueue.Admission.REPLACED, replaced.admission());
            assertEquals(CANCELLED, result(first.ticket()));
            var cancelled = queue.enqueueOrToggle(
                new TransferRequest(player, GAME),
                Duration.ofMillis(500)
            );
            assertEquals(TransferQueue.Admission.CANCELLED, cancelled.admission());
            assertEquals(CANCELLED, result(replaced.ticket()));
            assertEquals(0, queue.size());
            var tickets = new ArrayList<TransferQueue.Ticket>();
            for (int i = 0; i < 4; i++) {
                tickets.add(
                    queue.enqueue(new TransferRequest(f.join(), LOBBY), Duration.ofMillis(500))
                        .ticket()
                );
            }
            assertEquals(
                BUSY,
                result(
                    queue.enqueue(new TransferRequest(f.join(), LOBBY), Duration.ZERO)
                        .ticket()
                )
            );
            assertTrue(tickets.get(1).cancel());
            assertEquals(2, tickets.get(2).snapshot().position());
            assertEquals(CANCELLED, result(tickets.get(1)));
        }
    }

    @Test
    void rateWindowsRetriesAndRequestedNeverRetried() throws Exception {
        var calls = new ConcurrentHashMap<PlayerId, AtomicInteger>();
        var times = new ConcurrentLinkedQueue<Long>();
        try (var f = Fixtures.create();
            var queue = f.queue(
                request -> {
                    times.add(System.nanoTime());
                    int n = calls.computeIfAbsent(
                        request.player(),
                        p -> new AtomicInteger()
                    )
                        .incrementAndGet();
                    return CompletableFuture.completedStage(
                        TransferService.Result.of(n == 1 ? BUSY : REQUESTED)
                    );
                },
                new TransferQueue.Policy(
                    1,
                    Duration.ofMillis(150),
                    Duration.ofMillis(25),
                    Duration.ofSeconds(3),
                    3,
                    Set.of(BUSY)
                )
            )) {
            var p = f.join();
            var inserted = queue.enqueue(new TransferRequest(p, LOBBY), Duration.ZERO);
            assertEquals(REQUESTED, result(inserted.ticket()));
            assertEquals(2, calls.get(p).get());
            assertEquals(2, inserted.ticket().snapshot().attempts());
            Thread.sleep(60);
            assertEquals(2, calls.get(p).get());
            var first = times.poll();
            var second = times.poll();
            assertTrue(second - first >= TimeUnit.MILLISECONDS.toNanos(90));
        }
    }

    @Test
    void reconnectFencesDelayedRequestAndRetry() throws Exception {
        var calls = new AtomicInteger();
        var nativeResult = new CompletableFuture<TransferService.Result>();
        var entered = new CountDownLatch(1);
        try (var f = Fixtures.create();
            var queue = f.queue(
                request -> {
                    calls.incrementAndGet();
                    entered.countDown();
                    assertTrue(request.expectedSession().isPresent());
                    return nativeResult;
                },
                DEFAULT
            )) {
            var delayedPlayer = f.join();
            var delayed = queue.enqueue(
                new TransferRequest(delayedPlayer, LOBBY),
                Duration.ofMillis(100)
            );
            f.reconnect(delayedPlayer);
            assertEquals(SESSION_CHANGED, result(delayed.ticket()));
            assertEquals(0, calls.get());
            var retryPlayer = f.join();
            var active = queue.enqueue(new TransferRequest(retryPlayer, LOBBY), Duration.ZERO);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
            assertFalse(active.ticket().cancel());
            f.reconnect(retryPlayer);
            nativeResult.complete(TransferService.Result.of(BUSY));
            assertEquals(SESSION_CHANGED, result(active.ticket()));
            assertEquals(1, calls.get());
        }
    }

    @Test
    void expiryBehindRateLimitedHeadAndPhysicalDrain() throws Exception {
        var nativeResult = new CompletableFuture<TransferService.Result>();
        var entered = new CountDownLatch(1);
        try (var f = Fixtures.create()) {
            var queue = f.queue(
                request -> {
                    entered.countDown();
                    return nativeResult;
                },
                new TransferQueue.Policy(
                    1,
                    Duration.ofSeconds(1),
                    Duration.ofMillis(25),
                    Duration.ofMillis(150),
                    2,
                    Set.of(BUSY)
                )
            );
            var active = queue.enqueue(new TransferRequest(f.join(), LOBBY), Duration.ZERO);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var waiting = queue.enqueue(new TransferRequest(f.join(), LOBBY), Duration.ZERO);
            assertEquals(EXPIRED, result(waiting.ticket()));
            assertThrows(IllegalStateException.class, queue::close);
            assertFalse(active.ticket().result().toCompletableFuture().isDone());
            nativeResult.complete(TransferService.Result.of(CONNECTED));
            queue.close();
            assertEquals(CONNECTED, result(active.ticket()));
        }
    }

    @Test
    void lifecyclePendingCancelAndReceiptEvidence() throws Exception {
        var events = new LinkedBlockingQueue<TransferQueue.QueueEvent>();
        var policy = new TransferQueue.Policy(
            10,
            Duration.ofSeconds(1),
            Duration.ofMillis(25),
            Duration.ofSeconds(2),
            2,
            Set.of(BUSY),
            Duration.ofMillis(20)
        );
        try (var f = Fixtures.create();
            var queue = new TransferQueue(
                request -> CompletableFuture.completedStage(
                    TransferService.Result.of(REQUESTED)
                ),
                f.directory(),
                f.timers(),
                OWNER,
                LIMITS,
                t -> policy,
                events::add,
                error -> fail(error)
            )) {
            var delayed = queue.enqueue(new TransferRequest(f.join(), LOBBY), Duration.ofMillis(400))
                .ticket();
            assertEquals(TransferQueue.EventType.JOINED, events.poll(2, TimeUnit.SECONDS).type());
            assertEquals(TransferQueue.EventType.PENDING, events.poll(2, TimeUnit.SECONDS).type());
            assertTrue(delayed.cancel());
            assertEquals(CANCELLED, result(delayed));
            TransferQueue.QueueEvent terminal;
            do {
                terminal = events.poll(2, TimeUnit.SECONDS);
                assertNotNull(terminal);
            } while (terminal.type() != TransferQueue.EventType.TERMINAL);
            assertEquals(TransferQueue.ExitReason.CANCELLED, terminal.exit().orElseThrow());
            var request = new TransferRequest(f.join(), GAME);
            var immediate = queue.enqueue(request, Duration.ZERO).ticket();
            var receipt = immediate.receipt().toCompletableFuture().get(2, TimeUnit.SECONDS);
            assertEquals(request.requestId(), receipt.requestId());
            assertEquals(TransferReceipt.Evidence.REQUEST_DISPATCHED, receipt.evidence());
            assertEquals(REQUESTED, receipt.result().status());
        }
    }
}
