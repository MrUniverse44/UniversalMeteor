package me.blueslime.meteor.minecraft.status.runtime;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.api.StatusRules.*;
import me.blueslime.meteor.text.api.Text;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;

class StatusRouterTest {
    StatusSnapshot s(String name) {
        return new StatusSnapshot(
            Text.plain(name),
            new StatusSnapshot.Version("Meteor", 767),
            Optional.empty(),
            Optional.empty()
        );
    }

    Rule rule(String id, int priority, String host, String output) {
        return new Rule(
            id,
            priority,
            new Match(Optional.of(host), OptionalInt.empty(), Optional.empty()),
            s(output)
        );
    }

    StatusRules rules(List<Rule> r) {
        return new StatusRules(r, s("default"), Duration.ofNanos(10), Duration.ofNanos(5));
    }

    @Test
    void priorityAndExpiry() throws Exception {
        AtomicLong clock = new AtomicLong();
        AtomicInteger prepares = new AtomicInteger();
        try (var router = new StatusRouter<String>(
            s -> {
                prepares.incrementAndGet();
                return s.description().plain();
            },
            clock::get
        )) {
            router.replace(
                rules(
                    List.of(
                        rule("a", 1, "play.test", "low"),
                        rule("b", 2, "play.test", "high")
                    )
                )
            );
            var req = new StatusRequest("PLAY.TEST", OptionalInt.empty(), Optional.empty());
            assertEquals("high", router.select(req).orElseThrow().nativePresentation());
            clock.set(14);
            assertEquals("high", router.select(req).orElseThrow().nativePresentation());
            clock.set(15);
            assertEquals("default", router.select(req).orElseThrow().nativePresentation());
            assertEquals(3, prepares.get());
        }
    }

    @Test
    void failedReloadKeepsLastGood() throws Exception {
        try (var router = new StatusRouter<String>(
            s -> {
                if (s.description().plain().equals("bad")) {
                    throw new IllegalArgumentException();
                }
                return s.description().plain();
            }
        )) {
            router.replace(rules(List.of()));
            assertThrows(
                IllegalArgumentException.class,
                () -> router.replace(rules(List.of(rule("a", 1, "test", "bad"))))
            );
            assertEquals(
                "default",
                router.select(StatusRequest.unknown()).orElseThrow().nativePresentation()
            );
        }
    }

    @Test
    void protocolAndPrivacy() throws Exception {
        var match = new Match(Optional.empty(), OptionalInt.of(767), Optional.empty());
        try (var router = new StatusRouter<String>(s -> s.description().plain(), () -> 0L)) {
            router.replace(rules(List.of(new Rule("p", 1, match, s("767")))));
            assertEquals(
                "default",
                router.select(StatusRequest.unknown()).orElseThrow().nativePresentation()
            );
            assertEquals(
                "767",
                router.select(new StatusRequest("", OptionalInt.of(767), Optional.empty()))
                    .orElseThrow()
                    .nativePresentation()
            );
        }
    }

    @Test
    void lastKnownGoodSinglePublication() throws Exception {
        try (var publication = new StatusPublication<String>(
            s -> {
                if (s.description().plain().equals("bad")) {
                    throw new IllegalArgumentException();
                }
                return s.description().plain();
            }
        )) {
            assertTrue(publication.publish(s("good")));
            assertThrows(IllegalArgumentException.class, () -> publication.publish(s("bad")));
            assertEquals("good", publication.current().orElseThrow().nativePresentation());
        }
    }

    @Test
    void gateDrains() throws Exception {
        var gate = new PingGate();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        Thread t = Thread.ofVirtual()
            .start(
                () -> gate.run(
                    () -> {
                        entered.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                )
            );
        try {
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS));
            gate.seal();
            assertFalse(gate.drain(Duration.ofMillis(10)));
            gate.run(() -> fail("Sealed"));
        } finally {
            release.countDown();
            t.join();
        }
        assertTrue(gate.drain(Duration.ofSeconds(1)));
    }

    @Test
    void indexedHostWildcardPrecedenceAndFreshness() throws Exception {
        var clock = new AtomicLong();
        var prepares = new AtomicInteger();
        try (var router = new StatusRouter<String>(
            snapshot -> {
                prepares.incrementAndGet();
                return snapshot.description().plain();
            },
            clock::get
        )) {
            var common = new Rule(
                "common",
                10,
                new Match(Optional.empty(), OptionalInt.of(1), Optional.empty()),
                s("global")
            );
            var host = rule("host", 5, "play.test", "host");
            var other = rule("same", 5, "other.test", "host");
            var extra1 = rule("extra1", 4, "extra1.test", "host");
            var extra2 = rule("extra2", 4, "extra2.test", "host");
            router.replace(rules(List.of(common, host, other, extra1, extra2)));
            assertEquals(3, prepares.get());
            var request = new StatusRequest("play.test", OptionalInt.of(1), Optional.empty());
            assertEquals("global", router.select(request).orElseThrow().nativePresentation());
            assertEquals(
                StatusRouter.Freshness.FRESH,
                router.selectDetailed(request).orElseThrow().freshness()
            );
            clock.set(10);
            assertEquals(
                StatusRouter.Freshness.STALE,
                router.selectDetailed(request).orElseThrow().freshness()
            );
            assertEquals(
                "host",
                router.select(
                    new StatusRequest(
                        "PLAY.TEST",
                        OptionalInt.empty(),
                        Optional.empty()
                    )
                )
                    .orElseThrow()
                    .nativePresentation()
            );
            clock.set(15);
            assertEquals(
                StatusRouter.Freshness.FALLBACK,
                router.selectDetailed(request).orElseThrow().freshness()
            );
        }
    }

    @Test
    void suffixAndRangeWorkWithIndexedAndUnknownHosts() throws Exception {
        try (var router = new StatusRouter<String>(snapshot -> snapshot.description().plain(), () -> 0L)) {
            var range = new StatusRules.ProtocolRange(760, 769);
            var wildcard = new Rule(
                "wild",
                20,
                new Match(
                    Optional.of("*.example.test"),
                    OptionalInt.empty(),
                    Optional.empty(),
                    Optional.of(range)
                ),
                s("wild")
            );
            var list = new ArrayList<Rule>();
            list.add(wildcard);
            list.add(rule("exact", 5, "known.example.test", "exact"));
            for (int i = 0; i < 4; i++) {
                list.add(rule("extra" + i, 0, "extra" + i + ".test", "extra"));
            }
            router.replace(rules(list));
            assertEquals(
                "wild",
                router.select(
                    new StatusRequest(
                        "known.example.test",
                        OptionalInt.of(767),
                        Optional.empty()
                    )
                )
                    .orElseThrow()
                    .nativePresentation()
            );
            assertEquals(
                "wild",
                router.select(
                    new StatusRequest(
                        "other.sub.example.test",
                        OptionalInt.of(760),
                        Optional.empty()
                    )
                )
                    .orElseThrow()
                    .nativePresentation()
            );
            assertEquals(
                "exact",
                router.select(
                    new StatusRequest(
                        "known.example.test",
                        OptionalInt.empty(),
                        Optional.empty()
                    )
                )
                    .orElseThrow()
                    .nativePresentation()
            );
            assertEquals(
                "default",
                router.select(
                    new StatusRequest(
                        "example.test",
                        OptionalInt.of(767),
                        Optional.empty()
                    )
                )
                    .orElseThrow()
                    .nativePresentation()
            );
            assertEquals(
                "default",
                router.select(
                    new StatusRequest(
                        "other.example.test",
                        OptionalInt.of(770),
                        Optional.empty()
                    )
                )
                    .orElseThrow()
                    .nativePresentation()
            );
        }
    }
}
