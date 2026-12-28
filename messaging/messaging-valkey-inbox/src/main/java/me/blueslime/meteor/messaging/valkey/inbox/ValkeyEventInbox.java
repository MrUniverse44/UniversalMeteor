package me.blueslime.meteor.messaging.valkey.inbox;

import me.blueslime.meteor.messaging.api.EventInbox;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Duration;
import java.util.*;

/**
 * Atomic claim/complete/release with per-receiver/sender/message fencing. Borrowed Valkey client.
 */
public final class ValkeyEventInbox implements EventInbox {
    public record Settings(
        Duration processingLease,
        Duration completedRetention
    ) {
        public Settings {
            Objects.requireNonNull(processingLease);
            Objects.requireNonNull(completedRetention);
            if (processingLease.toMillis() < 100
                || processingLease.compareTo(Duration.ofMinutes(10)) > 0
                || completedRetention.compareTo(Duration.ofMinutes(12)) < 0
                || completedRetention.compareTo(Duration.ofDays(7)) > 0) {
                throw new IllegalArgumentException("Invalid inbox lease/retention");
            }
        }

        public static Settings defaults() {
            return new Settings(Duration.ofSeconds(30), Duration.ofMinutes(15));
        }
    }

    private static final String ACQUIRE = """
        local old=redis.call('GET',KEYS[1])
        if not old then
          redis.call('SET',KEYS[1],ARGV[1],'PX',ARGV[3])
          return 1
        end
        if string.sub(old,3,66) ~= ARGV[2] then return 4 end
        if string.sub(old,1,2) == 'D:' then return 2 end
        if string.sub(old,1,2) == 'R:' then return 3 end
        return 4
        """;
    private static final String COMPLETE = """
        if redis.call('GET',KEYS[1]) ~= ARGV[1] then return 0 end
        redis.call('SET',KEYS[1],ARGV[2],'PX',ARGV[3])
        return 1
        """;
    private static final String RENEW = """
        if redis.call('GET',KEYS[1]) ~= ARGV[1] then return 0 end
        return redis.call('PEXPIRE',KEYS[1],ARGV[2])
        """;
    private static final String RELEASE = """
        if redis.call('GET',KEYS[1]) ~= ARGV[1] then return 0 end
        return redis.call('DEL',KEYS[1])
        """;
    private final ValkeyClient client;
    private final String prefix;
    private final Settings settings;

    public ValkeyEventInbox(ValkeyClient client, String namespace, Settings settings) {
        this.client = Objects.requireNonNull(client);
        this.settings = Objects.requireNonNull(settings);
        if (!Objects.requireNonNull(namespace).matches("[A-Za-z0-9_.:-]{1,100}")) {
            throw new IllegalArgumentException("Invalid inbox namespace");
        }
        prefix = namespace + ":meteor:inbox:v1:";
    }

    @Override
    public Claim acquire(Key key, String sha256) {
        var lease = new Lease(key, UUID.randomUUID(), sha256);
        long result = ((Number) client.execute(
            j -> j.eval(
                ACQUIRE,
                List.of(key(key)),
                List.of(
                    running(lease),
                    sha256,
                    Long.toString(
                        settings.processingLease
                            .toMillis()
                    )
                )
            )
        ))
            .longValue();
        return switch ((int) result) {
        case 1 -> Claim.acquired(lease);
        case 2 -> Claim.of(Status.COMPLETED);
        case 3 -> Claim.of(Status.BUSY);
        case 4 -> Claim.of(Status.CONFLICT);
        default -> throw new IllegalStateException("Unexpected inbox acquire status");
        };
    }

    @Override
    public Optional<Duration> renewalInterval() {
        return Optional.of(settings.processingLease.dividedBy(3));
    }

    @Override
    public boolean renew(Lease lease) {
        return ((Number) client.execute(
            j -> j.eval(
                RENEW,
                List.of(key(lease.key())),
                List.of(
                    running(lease),
                    Long.toString(
                        settings.processingLease
                            .toMillis()
                    )
                )
            )
        ))
            .longValue() == 1;
    }

    @Override
    public boolean complete(Lease lease) {
        return ((Number) client.execute(
            j -> j.eval(
                COMPLETE,
                List.of(key(lease.key())),
                List.of(
                    running(lease),
                    "D:" + lease.sha256(),
                    Long.toString(
                        settings.completedRetention
                            .toMillis()
                    )
                )
            )
        ))
            .longValue() == 1;
    }

    @Override
    public boolean release(Lease lease) {
        return ((Number) client.execute(
            j -> j.eval(
                RELEASE,
                List.of(key(lease.key())),
                List.of(running(lease))
            )
        ))
            .longValue() == 1;
    }

    private static String running(Lease lease) {
        return "R:" + lease.sha256() + ":" + lease.token();
    }

    public String key(Key key) {
        try {
            String identity = key.receiver() + "\0" + key.sender() + "\0" + key.messageId();
            return prefix
                + HexFormat.of()
                    .formatHex(
                        MessageDigest.getInstance("SHA-256")
                            .digest(identity.getBytes(StandardCharsets.UTF_8))
                    );
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
