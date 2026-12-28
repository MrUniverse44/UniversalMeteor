package me.blueslime.meteor.messaging.valkey.streams;

import io.valkey.StreamEntryID;
import io.valkey.exceptions.JedisDataException;
import io.valkey.params.XAutoClaimParams;
import io.valkey.params.XPendingParams;
import io.valkey.params.XReadGroupParams;
import io.valkey.resps.StreamEntry;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.AcknowledgedMessageTransport;
import me.blueslime.meteor.messaging.api.MessageEnvelope;
import me.blueslime.meteor.messaging.codec.MessageCodec;
import me.blueslime.meteor.valkey.client.ValkeyClient;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;

/**
 * Optional retained transport for Valkey/Redis >= 6.2. A directed stream per node avoids unrelated
 * delivery. Broadcast has one durable group per node. Consumer instances are distinct. Stale
 * pending work is recovered with XAUTOCLAIM. ACK follows processing.
 */
public final class ValkeyStreamTransport implements AcknowledgedMessageTransport {
    public record Settings(
        int batchSize,
        int maxEntries,
        int maxWireBytes,
        int maxAttempts,
        Duration retention,
        Duration reclaimIdle,
        Duration pollInterval,
        Duration shutdownTimeout,
        boolean replayBroadcastOnFirstStart
    ) {
        public Settings {
            Objects.requireNonNull(retention);
            Objects.requireNonNull(reclaimIdle);
            Objects.requireNonNull(pollInterval);
            Objects.requireNonNull(shutdownTimeout);
            if (batchSize < 1
                || batchSize > 128
                || maxEntries < batchSize
                || maxEntries > 1_000_000
                || maxWireBytes < 256
                || maxWireBytes > 8 * 1024 * 1024
                || maxAttempts < 1
                || maxAttempts > 100
                || retention.compareTo(Duration.ofMinutes(12)) < 0
                || retention.compareTo(Duration.ofDays(7)) > 0
                || reclaimIdle.toMillis() < 100
                || reclaimIdle.compareTo(Duration.ofHours(1)) > 0
                || pollInterval.toMillis() < 10
                || pollInterval.toMillis() > 2000
                || shutdownTimeout.toMillis() < 100
                || shutdownTimeout.compareTo(Duration.ofMinutes(2)) > 0) {
                throw new IllegalArgumentException("Invalid stream messaging limits");
            }
        }

        public static Settings defaults() {
            return new Settings(
                16,
                10_000,
                1_048_576,
                8,
                Duration.ofMinutes(15),
                Duration.ofSeconds(30),
                Duration.ofMillis(250),
                Duration.ofSeconds(10),
                false
            );
        }
    }

    public record Stats(
        long delivered,
        long acknowledged,
        long discarded,
        long retried,
        long deferred,
        long deadLettered,
        long brokerFailures
    ) {}

    // Never evict non-expired pending work to make room: reject overload.
    private static final String APPEND = """
        local t = redis.call('TIME')
        local cutoff = math.max(0, t[1]*1000+math.floor(t[2]/1000)-tonumber(ARGV[1]))
        redis.call('XTRIM', KEYS[1], 'MINID', string.format('%.0f-0', cutoff))
        if redis.call('XLEN', KEYS[1]) >= tonumber(ARGV[2]) then
            return redis.error_reply('METEOR_STREAM_FULL retained limit reached')
        end
        return redis.call('XADD', KEYS[1], '*', 'wire', ARGV[3])
        """;
    // Count only failed business attempts. Broker delivery count includes claims and
    // admission deferrals, which must not exhaust a poison-message retry budget.
    private static final String RETRY = """
        local pending=redis.call('XPENDING',KEYS[1],ARGV[1],ARGV[2],ARGV[2],1)
        if #pending==0 or pending[1][2]~=ARGV[3] then return 0 end
        local count=redis.call('INCR',KEYS[3])
        redis.call('PEXPIRE',KEYS[3],ARGV[6])
        if count < tonumber(ARGV[7]) then return 1 end
        redis.call('XADD',KEYS[2],'MAXLEN',ARGV[4],'*',
          'stream',KEYS[1],'entry',ARGV[2],'consumer',ARGV[3],'wire',ARGV[5],'attempts',count)
        redis.call('XACK',KEYS[1],ARGV[1],ARGV[2])
        redis.call('DEL',KEYS[3])
        return 2
        """;
    // Fence ACK to the current owner. Retire the corresponding retry counter.
    private static final String ACK = """
        local count=0
        for i=4,#ARGV do
          local p=redis.call('XPENDING',KEYS[1],ARGV[1],ARGV[i],ARGV[i],1)
          if #p>0 and p[1][2]==ARGV[2] then
            count=count+redis.call('XACK',KEYS[1],ARGV[1],ARGV[i])
            redis.call('DEL',ARGV[3]..ARGV[i])
          end
        end
        return count
        """;

    private final ValkeyClient publisher, reader;
    private final Settings settings;
    private final NamespacedKey node;
    private final String prefix, broadcast, directed, group, consumer, deadLetters;
    private final boolean owned;
    private final CountDownLatch ready = new CountDownLatch(1);
    private final MessageCodec decoder;
    private final LongAdder delivered = new LongAdder(),
        acknowledged = new LongAdder(),
        discarded = new LongAdder(),
        retried = new LongAdder(),
        deferred = new LongAdder(),
        deadLettered = new LongAdder(),
        brokerFailures = new LongAdder();
    private volatile boolean stopping;
    private Thread worker;
    private volatile RuntimeException startupFailure;

    public ValkeyStreamTransport(
        ValkeyClient publisher,
        ValkeyClient reader,
        String namespace,
        NamespacedKey node,
        Settings settings
    ) {
        this(publisher, reader, namespace, node, settings, false);
    }

    private ValkeyStreamTransport(
        ValkeyClient publisher,
        ValkeyClient reader,
        String namespace,
        NamespacedKey node,
        Settings settings,
        boolean owned
    ) {
        this.publisher = Objects.requireNonNull(publisher);
        this.reader = Objects.requireNonNull(reader);
        if (publisher == reader) {
            throw new IllegalArgumentException("Dedicated reader pool required");
        }
        this.settings = Objects.requireNonNull(settings);
        this.node = Objects.requireNonNull(node);
        if (!Objects.requireNonNull(namespace).matches("[A-Za-z0-9_.:-]{1,100}")) {
            throw new IllegalArgumentException("Invalid stream namespace");
        }
        this.owned = owned;
        prefix = namespace + ":meteor:streams:v1:";
        broadcast = prefix + "broadcast";
        directed = prefix + "node:" + nodeHash(node);
        group = "node:" + nodeHash(node);
        consumer = UUID.randomUUID().toString();
        deadLetters = prefix + "dead:" + nodeHash(node);
        decoder = new MessageCodec(settings.maxWireBytes());
    }

    public static ValkeyStreamTransport connect(
        ValkeyClient.Config config,
        String namespace,
        NamespacedKey node,
        Settings settings
    ) {
        if (config.timeout().toMillis() <= settings.pollInterval().toMillis()) {
            throw new IllegalArgumentException("Socket timeout must exceed poll interval");
        }
        var pub = ValkeyClient.connect(config);
        try {
            var sub = ValkeyClient.connect(
                new ValkeyClient.Config(
                    config.host(),
                    config.port(),
                    config.user(),
                    config.password(),
                    config.database(),
                    config.tls(),
                    1,
                    config.timeout()
                )
            );
            try {
                return new ValkeyStreamTransport(pub, sub, namespace, node, settings, true);
            } catch (RuntimeException e) {
                sub.close();
                throw e;
            }
        } catch (RuntimeException e) {
            pub.close();
            throw e;
        }
    }

    @Override
    public OptionalInt wireLimit() {
        return OptionalInt.of(settings.maxWireBytes());
    }

    @Override
    public Optional<NamespacedKey> recipient() {
        return Optional.of(node);
    }

    public String broadcastStream() {
        return broadcast;
    }

    public String directedStream() {
        return directed;
    }

    public String consumerGroup() {
        return group;
    }

    public String deadLetterStream() {
        return deadLetters;
    }

    public Stats stats() {
        return new Stats(
            delivered.sum(),
            acknowledged.sum(),
            discarded.sum(),
            retried.sum(),
            deferred.sum(),
            deadLettered.sum(),
            brokerFailures.sum()
        );
    }

    @Override
    public synchronized void startAcknowledged(DeliveryReceiver receiver) throws Exception {
        Objects.requireNonNull(receiver);
        if (stopping || worker != null) {
            throw new IllegalStateException("Stream transport already started/closed");
        }
        worker = Thread.ofVirtual()
            .name("meteor-valkey-stream")
            .inheritInheritableThreadLocals(false)
            .start(() -> run(receiver));
        if (!ready.await(settings.shutdownTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
            throw new TimeoutException("Stream consumer group startup not confirmed");
        }
        if (startupFailure != null) {
            throw startupFailure;
        }
    }

    private void createGroup(String stream, StreamEntryID initial) {
        try {
            reader.execute(j -> j.xgroupCreate(stream, group, initial, true));
        } catch (JedisDataException ex) {
            if (ex.getMessage() == null || !ex.getMessage().startsWith("BUSYGROUP")) {
                throw ex;
            }
        }
    }

    private void run(DeliveryReceiver receiver) {
        try {
            createGroup(directed, new StreamEntryID("0-0"));
            createGroup(
                broadcast,
                settings.replayBroadcastOnFirstStart()
                    ? new StreamEntryID("0-0")
                    : StreamEntryID.XGROUP_LAST_ENTRY
            );
        } catch (RuntimeException ex) {
            startupFailure = ex;
            ready.countDown();
            return;
        }
        ready.countDown();
        var cursors = new HashMap<String, StreamEntryID>();
        var start = new StreamEntryID("0-0");
        cursors.put(directed, start);
        cursors.put(broadcast, start);
        long backoff = 50;
        try {
            while (!stopping) {
                try {
                    for (String stream : List.of(directed, broadcast)) {
                        if (stopping) {
                            break;
                        }
                        var prior = cursors.get(stream);
                        var reclaimed = reader.execute(
                            j -> j.xautoclaim(
                                stream,
                                group,
                                consumer,
                                settings.reclaimIdle().toMillis(),
                                prior,
                                XAutoClaimParams.xAutoClaimParams()
                                    .count(settings.batchSize())
                            )
                        );
                        if (reclaimed != null) {
                            cursors.put(stream, reclaimed.getKey());
                            process(stream, reclaimed.getValue(), receiver);
                        }
                    }
                    if (stopping) {
                        break;
                    }
                    var routes = new LinkedHashMap<String, StreamEntryID>();
                    routes.put(directed, StreamEntryID.XREADGROUP_UNDELIVERED_ENTRY);
                    routes.put(broadcast, StreamEntryID.XREADGROUP_UNDELIVERED_ENTRY);
                    var batch = reader.execute(
                        j -> j.xreadGroup(
                            group,
                            consumer,
                            XReadGroupParams.xReadGroupParams()
                                .count(settings.batchSize())
                                .block(
                                    (int) settings.pollInterval()
                                        .toMillis()
                                ),
                            routes
                        )
                    );
                    if (batch != null) {
                        for (var entry : batch) {
                            if (!stopping) {
                                process(entry.getKey(), entry.getValue(), receiver);
                            }
                        }
                    }
                    backoff = 50;
                } catch (RuntimeException failure) {
                    if (stopping) {
                        break;
                    }
                    brokerFailures.increment();
                    Thread.sleep(backoff);
                    backoff = Math.min(2000, backoff * 2);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            // Interrupting a virtual socket read may leave the thread interrupted. Clear
            // that flag for bounded broker cleanup, then restore it before exit.
            boolean interrupted = Thread.interrupted();
            try {
                // Removing a consumer with pending deliveries discards their PEL ownership. Only
                // retire an empty consumer.
                for (String stream : List.of(directed, broadcast)) {
                    try {
                        reader.execute(
                            j -> {
                                var pending = j.xpending(
                                    stream,
                                    group,
                                    XPendingParams.xPendingParams(
                                        StreamEntryID.MINIMUM_ID,
                                        StreamEntryID.MAXIMUM_ID,
                                        1
                                    )
                                        .consumer(consumer)
                                );
                                if (pending.isEmpty()) {
                                    j.xgroupDelConsumer(stream, group, consumer);
                                }
                                return null;
                            }
                        );
                    } catch (RuntimeException ignored) {
                        /* owning group persists for next process */
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void process(String stream, List<StreamEntry> entries, DeliveryReceiver receiver)
        throws InterruptedException {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        record Delivery(
            StreamEntry entry,
            String wire,
            CompletableFuture<Disposition> completion
        ) {}
        var work = new ArrayList<Delivery>(entries.size());
        for (var entry : entries) {
            if (stopping) {
                break;
            }
            String wire = entry.getFields() == null ? null : entry.getFields().get("wire");
            if (wire == null) {
                work.add(
                    new Delivery(
                        entry,
                        null,
                        CompletableFuture.completedFuture(Disposition.DISCARD)
                    )
                );
                continue;
            }
            byte[] bytes = wire.getBytes(StandardCharsets.UTF_8);
            delivered.increment();
            CompletableFuture<Disposition> future;
            try {
                future = bytes.length > settings.maxWireBytes()
                    ? CompletableFuture.completedFuture(Disposition.DISCARD)
                    : Objects.requireNonNull(receiver.receive(bytes))
                        .toCompletableFuture();
            } catch (RuntimeException failure) {
                future = CompletableFuture.completedFuture(Disposition.RETRY);
            }
            work.add(new Delivery(entry, wire, future));
        }
        String retryPrefix = stream + ":retry:" + group + ":";
        var ack = new ArrayList<String>(work.size() + 3);
        ack.add(group);
        ack.add(consumer);
        ack.add(retryPrefix);
        for (var delivery : work) {
            if (stopping) {
                break;
            }
            Disposition result;
            try {
                result = delivery.completion().get();
            } catch (ExecutionException | CancellationException e) {
                result = Disposition.RETRY;
            }
            if (result == null) {
                result = Disposition.RETRY;
            }
            String id = delivery.entry().getID().toString();
            if (result == Disposition.RETRY) {
                retried.increment();
                var args = List.of(
                    group,
                    id,
                    consumer,
                    Integer.toString(settings.maxEntries()),
                    Objects.requireNonNullElse(delivery.wire(), ""),
                    Long.toString(settings.retention().toMillis()),
                    Integer.toString(settings.maxAttempts())
                );
                long outcome = ((Number) reader.execute(
                    j -> j.eval(
                        RETRY,
                        List.of(
                            stream,
                            deadLetters,
                            retryPrefix + id
                        ),
                        args
                    )
                ))
                    .longValue();
                if (outcome == 2) {
                    deadLettered.increment();
                }
            } else if (result == Disposition.DEFER) {
                deferred.increment();
                // Leave pending. XAUTOCLAIM will recover after reclaimIdle without spending
                // business retry attempts.
            } else {
                if (result == Disposition.DISCARD) {
                    discarded.increment();
                }
                ack.add(id);
            }
        }
        if (ack.size() > 3 && !stopping) {
            acknowledged.add(
                ((Number) reader.execute(j -> j.eval(ACK, List.of(stream), ack))).longValue()
            );
        }
    }

    @Override
    public Receipt publish(byte[] wire) {
        return publish(decoder.decode(wire), wire);
    }

    @Override
    public Receipt publish(MessageEnvelope envelope, byte[] wire) {
        Objects.requireNonNull(envelope);
        Objects.requireNonNull(wire);
        if (stopping || worker == null || startupFailure != null) {
            throw new IllegalStateException("Stream transport unavailable");
        }
        if (!node.equals(envelope.sender())) {
            throw new IllegalArgumentException("Envelope sender differs from transport node");
        }
        if (wire.length > settings.maxWireBytes()) {
            throw new IllegalArgumentException("Stream wire size exceeded");
        }
        var target = envelope.target().map(id -> prefix + "node:" + nodeHash(id)).orElse(broadcast);
        final String payload;
        try {
            payload = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(wire))
                .toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Stream wire must be UTF-8", e);
        }
        publisher.execute(
            j -> j.eval(
                APPEND,
                List.of(target),
                List.of(
                    Long.toString(settings.retention().toMillis()),
                    Integer.toString(settings.maxEntries()),
                    payload
                )
            )
        );
        return new Receipt(Publication.DURABLE_ACCEPTED, OptionalInt.empty());
    }

    private static String nodeHash(NamespacedKey id) {
        try {
            return HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(id.toString().getBytes(StandardCharsets.UTF_8))
                );
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @Override
    public void close() throws Exception {
        Thread thread;
        synchronized (this) {
            stopping = true;
            thread = worker;
        }
        if (thread != null) {
            if (thread == Thread.currentThread()) {
                throw new IllegalStateException("Cannot join stream consumer worker");
            }
            thread.interrupt();
            thread.join(settings.shutdownTimeout().toMillis());
            if (thread.isAlive()) {
                throw new IllegalStateException("Stream consumer did not retire");
            }
        }
        if (owned) {
            try {
                reader.close();
            } finally {
                publisher.close();
            }
        }
    }
}
