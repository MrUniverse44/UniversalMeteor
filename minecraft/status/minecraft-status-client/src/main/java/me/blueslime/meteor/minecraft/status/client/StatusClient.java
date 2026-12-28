package me.blueslime.meteor.minecraft.status.client;

import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.api.StatusSnapshot.*;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.text.api.Text;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Minecraft Java status protocol (1.7+), one bounded connection per configured endpoint. */
public final class StatusClient implements AutoCloseable {
    public record Response(
        StatusSnapshot status,
        Duration elapsed
    ) {}

    private static final int MAX_PACKET = 524288;
    private final TaskScope tasks;
    private final TaskExecutor dns;
    private final Resolver resolver;
    private final long timeoutNanos;

    /**
     * Resolver runs on a separate bounded scope, so a slow JVM DNS lookup cannot consume the query
     * deadline.
     */
    @FunctionalInterface
    public interface Resolver {
        InetAddress[] resolve(String host) throws IOException;
    }

    public StatusClient(TaskExecutor io, NamespacedKey owner, Duration timeout) {
        this(io, owner, timeout, InetAddress::getAllByName, TaskLimits.of(4, 16));
    }

    public StatusClient(
        TaskExecutor io,
        NamespacedKey owner,
        Duration timeout,
        Resolver resolver,
        TaskLimits resolverLimits
    ) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(io);
        long ms = timeout.toMillis();
        if (ms < 1 || ms > 30000) {
            throw new IllegalArgumentException("Timeout 1..30000 ms");
        }
        timeoutNanos = timeout.toNanos();
        this.resolver = Objects.requireNonNull(resolver);
        tasks = io.openScope(owner);
        dns = TaskExecutor.io(owner + "/dns", Objects.requireNonNull(resolverLimits));
    }

    /** Deadline includes task queue, DNS, connection, writing, receiving and parse. */
    public TaskHandle<Response> queryTask(ServerEndpoint endpoint, int protocol) {
        Objects.requireNonNull(endpoint);
        long start = System.nanoTime();
        return tasks.submit(
            token -> {
                token.checkpoint();
                if (System.nanoTime() - start >= timeoutNanos) {
                    throw new TimeoutException("Status query queue deadline elapsed");
                }
                return request(endpoint, protocol, start, token);
            }
        );
    }

    public CompletionStage<Response> query(ServerEndpoint endpoint, int protocol) {
        return queryTask(endpoint, protocol).result().thenApply(TaskResult::orThrow);
    }

    private InetAddress[] resolve(ServerEndpoint endpoint, long deadline, CancellationToken token)
        throws IOException, InterruptedException {
        try {
            return new InetAddress[] { InetAddress.ofLiteral(endpoint.host()) };
        } catch (IllegalArgumentException notLiteral) {
            /* Explicit configured DNS hostname. */
        }
        TaskHandle<InetAddress[]> job = dns.submit(ignored -> resolver.resolve(endpoint.host()));
        try {
            token.checkpoint();
            var result = job.await(Duration.ofNanos(remaining(deadline)));
            return switch (result) {
            case TaskResult.Success<InetAddress[]>(var value) -> {
                if (value == null || value.length == 0) {
                    throw new UnknownHostException(endpoint.host());
                }
                yield value.clone();
            }
            case TaskResult.Failure<InetAddress[]>(var error) -> {
                if (error instanceof IOException io) {
                    throw io;
                }
                if (error instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (error instanceof Error fatal) {
                    throw fatal;
                }
                throw new IOException("Resolver failed", error);
            }
            case TaskResult.Cancelled<InetAddress[]>(var reason, var cause) ->
                throw new CancellationException("DNS resolution cancelled: " + reason);
            };
        } catch (TimeoutException ex) {
            throw new SocketTimeoutException("DNS deadline elapsed");
        } finally {
            job.cancel();
        }
    }

    private Response request(
        ServerEndpoint endpoint,
        int protocol,
        long start,
        CancellationToken token
    )
        throws IOException, InterruptedException {
        long deadline = start + timeoutNanos;
        StatusFailure.Phase phase = StatusFailure.Phase.DNS;
        try {
            remaining(deadline);
            InetAddress[] addresses = resolve(endpoint, deadline, token);
            phase = StatusFailure.Phase.CONNECT;
            // Retry alternative IPs only while connecting, never after a status request was sent.
            IOException last = null;
            for (var address : addresses) {
                token.checkpoint();
                remaining(deadline);
                try (SocketChannel socket = SocketChannel.open();
                    Selector selector = Selector.open()) {
                    socket.configureBlocking(false);
                    var key = socket.register(selector, SelectionKey.OP_CONNECT);
                    try {
                        if (!socket.connect(new InetSocketAddress(address, endpoint.port()))) {
                            while (!socket.finishConnect()) {
                                ready(selector, key, SelectionKey.OP_CONNECT, deadline, token);
                            }
                        }
                    } catch (IOException failure) {
                        last = failure;
                        continue;
                    }
                    phase = StatusFailure.Phase.WRITE;
                    var packet = new ByteArrayOutputStream();
                    var out = new DataOutputStream(packet);
                    writeVar(out, 0);
                    writeVar(out, protocol);
                    byte[] host = endpoint.host().getBytes(StandardCharsets.UTF_8);
                    writeVar(out, host.length);
                    out.write(host);
                    out.writeShort(endpoint.port());
                    writeVar(out, 1);
                    var wire = new ByteArrayOutputStream();
                    writeVar(wire, packet.size());
                    packet.writeTo(wire);
                    wire.write(new byte[] { 1, 0 });
                    ByteBuffer request = ByteBuffer.wrap(wire.toByteArray());
                    while (request.hasRemaining()) {
                        token.checkpoint();
                        remaining(deadline);
                        if (socket.write(request) == 0) {
                            ready(selector, key, SelectionKey.OP_WRITE, deadline, token);
                        }
                    }
                    phase = StatusFailure.Phase.READ;
                    // Buffer exactly the frame. No per-byte socket timeout reset.
                    ByteBuffer one = ByteBuffer.allocate(1);
                    int length = 0;
                    for (int i = 0; i < 5; i++) {
                        one.clear();
                        read(socket, selector, key, one, deadline, token);
                        int value = one.get(0) & 255;
                        if (i == 4 && (value & 0xf0) != 0) {
                            phase = StatusFailure.Phase.PROTOCOL;
                            throw new IOException("VarInt overflow");
                        }
                        length |= (value & 127) << (i * 7);
                        if ((value & 128) == 0) {
                            break;
                        }
                        if (i == 4) {
                            phase = StatusFailure.Phase.PROTOCOL;
                            throw new IOException("VarInt too long");
                        }
                    }
                    if (length < 1 || length > MAX_PACKET) {
                        phase = StatusFailure.Phase.PROTOCOL;
                        throw new IOException("Invalid status packet length");
                    }
                    ByteBuffer contents = ByteBuffer.allocate(length);
                    read(socket, selector, key, contents, deadline, token);
                    phase = StatusFailure.Phase.PROTOCOL;
                    var payload = new ByteArrayInputStream(contents.array());
                    if (readVar(payload) != 0) {
                        throw new IOException("Unexpected status packet");
                    }
                    int size = readVar(payload);
                    if (size < 1 || size != payload.available()) {
                        throw new IOException("Invalid status JSON length");
                    }
                    String json = StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(payload.readNBytes(size)))
                        .toString();
                    StatusSnapshot status = parse(json);
                    token.checkpoint();
                    remaining(deadline);
                    return new Response(status, Duration.ofNanos(System.nanoTime() - start));
                }
            }
            throw last == null ? new IOException("No addresses resolved") : last;
        } catch (IOException ex) {
            throw new StatusFailure(phase, ex instanceof SocketTimeoutException, ex);
        } catch (CancellationException | RejectedExecutionException ex) {
            throw ex;
        } catch (IllegalArgumentException
            | IllegalStateException
            | JsonParseException
            | ArithmeticException
            | NullPointerException ex) {
            throw new StatusFailure(phase, false, ex);
        }
    }

    private static void read(
        SocketChannel socket,
        Selector selector,
        SelectionKey key,
        ByteBuffer target,
        long deadline,
        CancellationToken token
    )
        throws IOException, InterruptedException {
        while (target.hasRemaining()) {
            token.checkpoint();
            remaining(deadline);
            int count = socket.read(target);
            if (count < 0) {
                throw new EOFException("Truncated status packet");
            }
            if (count == 0) {
                ready(selector, key, SelectionKey.OP_READ, deadline, token);
            }
        }
    }

    private static void ready(
        Selector selector,
        SelectionKey key,
        int operation,
        long deadline,
        CancellationToken token
    )
        throws IOException, InterruptedException {
        key.interestOps(operation);
        selector.selectedKeys().clear();
        while (true) {
            token.checkpoint();
            long ns = remaining(deadline);
            long millis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(ns));
            if (selector.select(millis) > 0) {
                selector.selectedKeys().clear();
                return;
            }
        }
    }

    private static long remaining(long deadline) throws SocketTimeoutException {
        long ns = deadline - System.nanoTime();
        if (ns <= 0) {
            throw new SocketTimeoutException("Status deadline elapsed");
        }
        return ns;
    }

    static StatusSnapshot parse(String json) throws IOException {
        var reader = new JsonReader(new StringReader(json));
        reader.setStrictness(Strictness.STRICT);
        reader.setNestingLimit(64);
        var root = JsonParser.parseReader(reader).getAsJsonObject();
        if (reader.peek() != JsonToken.END_DOCUMENT) {
            throw new IOException("Trailing JSON");
        }
        var version = root.getAsJsonObject("version");
        var v = new Version(version.get("name").getAsString(), integer(version.get("protocol")));
        Optional<Players> players = Optional.empty();
        if (root.has("players") && !root.get("players").isJsonNull()) {
            var p = root.getAsJsonObject("players");
            var sample = new ArrayList<Sample>();
            if (p.has("sample") && !p.get("sample").isJsonNull()) {
                for (var element : p.getAsJsonArray("sample")) {
                    if (sample.size() >= 256) {
                        throw new IllegalArgumentException("Sample limit");
                    }
                    var s = element.getAsJsonObject();
                    sample.add(
                        new Sample(
                            new PlayerId(UUID.fromString(s.get("id").getAsString())),
                            s.get("name").getAsString()
                        )
                    );
                }
            }
            players = Optional.of(
                new Players(integer(p.get("online")), integer(p.get("max")), sample)
            );
        }
        var description = new StringBuilder();
        flatten(root.get("description"), description, 0);
        Optional<Icon> icon = root.has("favicon") && !root.get("favicon").isJsonNull()
            ? Optional.of(new Icon(root.get("favicon").getAsString()))
            : Optional.empty();
        return new StatusSnapshot(Text.plain(description.toString()), v, players, icon);
    }

    private static int integer(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Expected integer");
        }
        return value.getAsBigDecimal().intValueExact();
    }

    private static void flatten(JsonElement element, StringBuilder out, int depth) {
        if (depth > 32 || out.length() > 65536) {
            throw new IllegalArgumentException("Description bounds");
        }
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonPrimitive()) {
            out.append(element.getAsString());
        } else if (element.isJsonArray()) {
            for (var x : element.getAsJsonArray()) {
                flatten(x, out, depth + 1);
            }
        } else {
            var obj = element.getAsJsonObject();
            if (obj.has("text")) {
                flatten(obj.get("text"), out, depth + 1);
            } else if (obj.has("translate")) {
                flatten(obj.get("translate"), out, depth + 1);
            }
            if (obj.has("extra")) {
                flatten(obj.get("extra"), out, depth + 1);
            }
        }
        if (out.length() > 65536) {
            throw new IllegalArgumentException("Description bounds");
        }
    }

    static int readVar(InputStream in) throws IOException {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException();
            }
            if (i == 4 && (b & 0xf0) != 0) {
                throw new IOException("VarInt overflow");
            }
            value |= (b & 127) << (i * 7);
            if ((b & 128) == 0) {
                return value;
            }
        }
        throw new IOException("VarInt too long");
    }

    static void writeVar(OutputStream out, int n) throws IOException {
        do {
            int b = n & 127;
            n >>>= 7;
            if (n != 0) {
                b |= 128;
            }
            out.write(b);
        } while (n != 0);
    }

    @Override
    public void close() {
        tasks.shutdown();
        dns.shutdown();
        // A blocked JVM DNS call may ignore interruption. Never claim physical retirement until it
        // exits.
        RuntimeException failure = null;
        try {
            tasks.close();
        } catch (RuntimeException ex) {
            failure = ex;
        }
        try {
            dns.close();
        } catch (RuntimeException ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
