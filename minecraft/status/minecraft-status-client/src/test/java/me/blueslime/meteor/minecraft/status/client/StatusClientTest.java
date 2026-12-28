package me.blueslime.meteor.minecraft.status.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.*;

class StatusClientTest {
    static final String JSON = "{\"version\":{\"name\":\"1.21\",\"protocol\":767},\"players\":{\"max\":100,\"online\":9},\"description\":{\"text\":\"Hello\",\"extra\":[{\"text\":\" world\"}]}}";

    @Test
    void parse() throws Exception {
        var s = StatusClient.parse(JSON);
        assertEquals("Hello world", s.description().plain());
        assertEquals(767, s.version().protocol());
        assertEquals(9, s.players().orElseThrow().online());
    }

    @Test
    void malformedValues() {
        assertThrows(
            RuntimeException.class,
            () -> StatusClient.parse(JSON.replace("\"online\":9", "\"online\":9.5"))
        );
        assertThrows(
            RuntimeException.class,
            () -> StatusClient.parse(JSON.replace("\"max\":100", "\"max\":-1"))
        );
    }

    @Test
    void varintBounds() throws Exception {
        var b = new ByteArrayOutputStream();
        StatusClient.writeVar(b, 767);
        assertEquals(767, StatusClient.readVar(new ByteArrayInputStream(b.toByteArray())));
        assertThrows(
            IOException.class,
            () -> StatusClient.readVar(
                new ByteArrayInputStream(new byte[] { -1, -1, -1, -1, -1 })
            )
        );
    }

    @Test
    void loopbackProtocol() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            var io = TaskExecutor.io("status", TaskLimits.of(2, 4));
            var client = new StatusClient(
                io,
                NamespacedKey.parse("test:status"),
                Duration.ofSeconds(3)
            )) {
            var fixture = new CompletableFuture<Void>();
            Thread thread = Thread.ofVirtual()
                .start(
                    () -> {
                        try (var peer = server.accept()) {
                            peer.setSoTimeout(2000);
                            var in = peer.getInputStream();
                            int size = StatusClient.readVar(in);
                            var handshake = new DataInputStream(
                                new ByteArrayInputStream(
                                    in.readNBytes(size)
                                )
                            );
                            assertEquals(0, StatusClient.readVar(handshake));
                            assertEquals(767, StatusClient.readVar(handshake));
                            int host = StatusClient.readVar(handshake);
                            assertFalse(
                                new String(
                                    handshake.readNBytes(host),
                                    StandardCharsets.UTF_8
                                )
                                    .isBlank()
                            );
                            assertEquals(
                                server.getLocalPort(),
                                handshake.readUnsignedShort()
                            );
                            assertEquals(1, StatusClient.readVar(handshake));
                            assertEquals(1, StatusClient.readVar(in));
                            assertEquals(0, StatusClient.readVar(in));
                            var payload = new ByteArrayOutputStream();
                            StatusClient.writeVar(payload, 0);
                            byte[] json = JSON.getBytes(StandardCharsets.UTF_8);
                            StatusClient.writeVar(payload, json.length);
                            payload.write(json);
                            StatusClient.writeVar(
                                peer.getOutputStream(),
                                payload.size()
                            );
                            payload.writeTo(peer.getOutputStream());
                            peer.getOutputStream().flush();
                            fixture.complete(null);
                        } catch (Throwable ex) {
                            fixture.completeExceptionally(ex);
                        }
                    }
                );
            var result = client.query(
                new ServerEndpoint(
                    server.getInetAddress().getHostAddress(),
                    server.getLocalPort()
                ),
                767
            )
                .toCompletableFuture()
                .get(4, TimeUnit.SECONDS);
            assertEquals("Hello world", result.status().description().plain());
            fixture.get(3, TimeUnit.SECONDS);
            thread.join();
        }
    }

    @Test
    void rejectsOversizedFrame() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            var io = TaskExecutor.io("status", TaskLimits.of(1, 2));
            var client = new StatusClient(
                io,
                NamespacedKey.parse("test:status"),
                Duration.ofSeconds(2)
            )) {
            Thread.ofVirtual()
                .start(
                    () -> {
                        try (var peer = server.accept()) {
                            StatusClient.writeVar(peer.getOutputStream(), 600000);
                            peer.getOutputStream().flush();
                        } catch (IOException ignored) {}
                    }
                );
            assertThrows(
                ExecutionException.class,
                () -> client.query(
                    new ServerEndpoint(
                        server.getInetAddress().getHostAddress(),
                        server.getLocalPort()
                    ),
                    767
                )
                    .toCompletableFuture()
                    .get(3, TimeUnit.SECONDS)
            );
        }
    }

    @Test
    void dnsDeadlineDoesNotWaitForUncooperativeResolver() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var io = TaskExecutor.io("status", TaskLimits.of(1, 2));
            var client = new StatusClient(
                io,
                NamespacedKey.parse("test:dns"),
                Duration.ofMillis(150),
                host -> {
                    entered.countDown();
                    while (release.getCount() != 0) {
                        try {
                            release.await();
                        } catch (InterruptedException ignored) {}
                    }
                    return new InetAddress[] { InetAddress.getLoopbackAddress() };
                },
                TaskLimits.of(1, 2)
            )) {
            try {
                var request = client.query(new ServerEndpoint("slow.example.test", 25565), 767)
                    .toCompletableFuture();
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                var problem = assertThrows(
                    ExecutionException.class,
                    () -> request.get(2, TimeUnit.SECONDS)
                );
                var failure = assertInstanceOf(StatusFailure.class, problem.getCause());
                assertEquals(StatusFailure.Phase.DNS, failure.phase());
                assertTrue(failure.timedOut());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void slowPeerCannotExtendWholeResponseDeadline() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            var io = TaskExecutor.io("status", TaskLimits.of(1, 2));
            var client = new StatusClient(
                io,
                NamespacedKey.parse("test:slow"),
                Duration.ofMillis(250)
            )) {
            var finished = new CompletableFuture<Void>();
            Thread.ofVirtual()
                .start(
                    () -> {
                        try (var peer = server.accept()) {
                            var output = peer.getOutputStream();
                            StatusClient.writeVar(output, 30);
                            output.flush();
                            for (int i = 0; i < 30; i++) {
                                Thread.sleep(50);
                                output.write(0);
                                output.flush();
                            }
                        } catch (Exception ignored) {} finally {
                            finished.complete(null);
                        }
                    }
                );
            var problem = assertThrows(
                ExecutionException.class,
                () -> client.query(
                    new ServerEndpoint(
                        server.getInetAddress()
                            .getHostAddress(),
                        server.getLocalPort()
                    ),
                    767
                )
                    .toCompletableFuture()
                    .get(3, TimeUnit.SECONDS)
            );
            var failure = assertInstanceOf(StatusFailure.class, problem.getCause());
            assertTrue(failure.timedOut());
            assertTrue(failure.tcpReached());
            assertEquals(StatusFailure.Phase.READ, failure.phase());
            finished.get(3, TimeUnit.SECONDS);
        }
    }
}
