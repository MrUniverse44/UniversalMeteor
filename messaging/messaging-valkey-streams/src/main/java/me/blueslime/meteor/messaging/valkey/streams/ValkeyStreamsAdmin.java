package me.blueslime.meteor.messaging.valkey.streams;

import me.blueslime.meteor.valkey.client.ValkeyClient;
import java.time.Duration;
import java.util.*;

/**
 * Explicit offline maintenance for retained streams. No replay or deletion is performed on ordinary
 * startup.
 */
public final class ValkeyStreamsAdmin {
    public record Entry(
        String id,
        Map<String, String> fields
    ) {
        public Entry {
            Objects.requireNonNull(id);
            fields = Map.copyOf(fields);
        }
    }

    public record Backlog(
        long retained,
        long pending,
        Optional<String> oldestPending,
        Optional<String> newestPending
    ) {}

    private static final String REWIND = """
        local pending=redis.call('XPENDING',KEYS[1],ARGV[1])
        if pending[1]~=0 then return redis.error_reply('METEOR_REPLAY_PENDING') end
        local consumers=redis.call('XINFO','CONSUMERS',KEYS[1],ARGV[1])
        if #consumers~=0 then return redis.error_reply('METEOR_REPLAY_CONSUMERS_PRESENT') end
        return redis.call('XGROUP','SETID',KEYS[1],ARGV[1],ARGV[2])
        """;
    private static final String RETIRE = """
        local consumers=redis.call('XINFO','CONSUMERS',KEYS[1],ARGV[1])
        for _, consumer in ipairs(consumers) do
          local name=nil; local pending=nil; local idle=nil
          for i=1,#consumer,2 do
            if consumer[i]=='name' then name=consumer[i+1]
            elseif consumer[i]=='pending' then pending=consumer[i+1]
            elseif consumer[i]=='idle' then idle=consumer[i+1] end
          end
          if name==ARGV[2] then
            if pending~=0 or idle<tonumber(ARGV[3]) then return 0 end
            redis.call('XGROUP','DELCONSUMER',KEYS[1],ARGV[1],ARGV[2])
            return 1
          end
        end
        return 0
        """;
    private final ValkeyClient client;
    private final String prefix;

    public ValkeyStreamsAdmin(ValkeyClient client, String namespace) {
        this.client = Objects.requireNonNull(client);
        if (!Objects.requireNonNull(namespace).matches("[A-Za-z0-9_.:-]{1,100}")) {
            throw new IllegalArgumentException("Invalid namespace");
        }
        prefix = namespace + ":meteor:streams:v1:";
    }

    /** Bounded retained history or DLQ inspection. Entries are detached and immutable. */
    public List<Entry> read(String stream, String start, String end, int limit) {
        requireStream(stream, true);
        range(start);
        range(end);
        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("Read limit");
        }
        return client.execute(j -> j.xrange(stream, start, end, limit)).stream()
            .map(row -> new Entry(row.getID().toString(), row.getFields()))
            .toList();
    }

    public Backlog backlog(String stream, String group) {
        requireStream(stream, false);
        requireGroup(group);
        return client.execute(
            j -> {
                var pending = j.xpending(stream, group);
                return new Backlog(
                    j.xlen(stream),
                    pending.getTotal(),
                    Optional.ofNullable(pending.getMinId()).map(Object::toString),
                    Optional.ofNullable(pending.getMaxId()).map(Object::toString)
                );
            }
        );
    }

    /**
     * Explicitly rewind an OFFLINE group, after closing all its consumers. Refuses pending work and
     * any registered consumer. Replay preserves original IDs/TTL. Idempotency stores may suppress
     * already-completed events.
     */
    public void rewindOffline(String stream, String group, String afterId) {
        requireStream(stream, false);
        requireGroup(group);
        if (!Objects.requireNonNull(afterId).matches("[0-9]+-[0-9]+")) {
            throw new IllegalArgumentException("Exact stream cursor required");
        }
        client.execute(j -> j.eval(REWIND, List.of(stream), List.of(group, afterId)));
    }

    /**
     * Operator asserts node offline. Only an empty, idle named consumer can be removed. Never
     * discards pending work.
     */
    public boolean retireEmptyOfflineConsumer(
        String stream,
        String group,
        String consumer,
        Duration minimumIdle
    ) {
        requireStream(stream, false);
        requireGroup(group);
        if (!Objects.requireNonNull(consumer).matches("[A-Za-z0-9_.:-]{1,128}")
            || minimumIdle.compareTo(Duration.ofMinutes(1)) < 0) {
            throw new IllegalArgumentException("Offline consumer retirement limits");
        }
        return ((Number) client.execute(
            j -> j.eval(
                RETIRE,
                List.of(stream),
                List.of(
                    group,
                    consumer,
                    Long.toString(
                        minimumIdle.toMillis()
                    )
                )
            )
        ))
            .longValue() == 1;
    }

    private void requireStream(String stream, boolean deadLetters) {
        if (!Objects.requireNonNull(stream).startsWith(prefix)) {
            throw new IllegalArgumentException("Foreign stream namespace");
        }
        String suffix = stream.substring(prefix.length());
        if (!suffix.equals("broadcast")
            && !suffix.matches("node:[a-f0-9]{64}")
            && !(deadLetters && suffix.matches("dead:[a-f0-9]{64}"))) {
            throw new IllegalArgumentException("Unsupported retained stream");
        }
    }

    private static void requireGroup(String group) {
        if (!Objects.requireNonNull(group).matches("node:[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Invalid consumer group");
        }
    }

    private static void range(String value) {
        if (!Objects.requireNonNull(value).matches("(?:-|\\+|[0-9]+-[0-9]+)")) {
            throw new IllegalArgumentException("Invalid range ID");
        }
    }
}
