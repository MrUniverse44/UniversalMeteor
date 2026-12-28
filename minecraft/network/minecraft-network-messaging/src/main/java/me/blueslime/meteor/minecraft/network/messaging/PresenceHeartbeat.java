package me.blueslime.meteor.minecraft.network.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.messaging.api.MessageTopic;
import java.time.*;
import java.util.*;

/**
 * Complete detached heartbeat, not an increment/decrement stream. No IP, credentials, native player
 * or world objects.
 */
public record PresenceHeartbeat(
    NamespacedKey node,
    UUID incarnation,
    long startedMillis,
    long sequence,
    Role role,
    boolean online,
    Duration lease,
    List<PlayerPresence> players,
    List<BackendPresence> backends,
    long fencingEpoch
) {
    public enum Role {
        BACKEND,
        PROXY
    }

    public record PlayerPresence(
        PlayerId id,
        String name,
        Optional<ServerId> server
    ) {
        public PlayerPresence {
            Objects.requireNonNull(id);
            if (Objects.requireNonNull(name).isBlank() || name.length() > 64) {
                throw new IllegalArgumentException("Player name");
            }
            Objects.requireNonNull(server);
            if (server.map(serverId -> serverId.value().toString().length() > 256).orElse(false)) {
                throw new IllegalArgumentException("Server ID length");
            }
        }
    }

    public record BackendPresence(
        ServerId id,
        BackendDirectory.Health health
    ) {
        public BackendPresence {
            Objects.requireNonNull(id);
            Objects.requireNonNull(health);
            if (id.value().toString().length() > 256) {
                throw new IllegalArgumentException("Server ID length");
            }
        }
    }

    /** Legacy v1 heartbeat: no distributed fencing authority. */
    public PresenceHeartbeat(
        NamespacedKey node,
        UUID incarnation,
        long startedMillis,
        long sequence,
        Role role,
        boolean online,
        Duration lease,
        List<PlayerPresence> players,
        List<BackendPresence> backends
    ) {
        this(node, incarnation, startedMillis, sequence, role, online, lease, players, backends, 0);
    }

    public PresenceHeartbeat {
        Objects.requireNonNull(node);
        Objects.requireNonNull(incarnation);
        Objects.requireNonNull(role);
        Objects.requireNonNull(lease);
        players = List.copyOf(players);
        backends = List.copyOf(backends);
        if (fencingEpoch < 0
            || startedMillis < 0
            || sequence < 1
            || node.toString().length() > 256
            || lease.toMillis() < 1
            || lease.compareTo(Duration.ofMinutes(2)) > 0
            || !lease.equals(Duration.ofMillis(lease.toMillis()))
            || players.size() > 20000
            || backends.size() > 4096
            || (!online && (!players.isEmpty() || !backends.isEmpty()))) {
            throw new IllegalArgumentException("Invalid presence heartbeat");
        }
        if (players.stream().map(PlayerPresence::id).distinct().count() != players.size()
            || backends.stream().map(BackendPresence::id).distinct().count() != backends.size()) {
            throw new IllegalArgumentException("Duplicate presence IDs");
        }
    }

    public static final MessageTopic<PresenceHeartbeat> TOPIC = new MessageTopic<>(
        NamespacedKey.parse("meteor:presence/heartbeat"),
        1,
        Codec.of(h -> encode(h, false), v -> decode(v, false))
    );
    public static final MessageTopic<PresenceHeartbeat> FENCED_TOPIC = new MessageTopic<>(
        TOPIC.key(),
        2,
        Codec.of(h -> encode(h, true), v -> decode(v, true))
    );

    private static DataValue encode(PresenceHeartbeat h, boolean fenced) {
        if (fenced != (h.fencingEpoch > 0)) {
            throw new IllegalArgumentException("Presence wire version differs from fencing mode");
        }
        var rows = h.players.stream()
            .map(
                p -> (DataValue) DataValue.object(
                    Map.of(
                        "uuid",
                        DataValue.string(
                            p.id.value().toString()
                        ),
                        "name",
                        DataValue.string(p.name),
                        "server",
                        p.server
                            .<DataValue>map(
                                x -> DataValue
                                    .string(
                                        x.value()
                                            .toString()
                                    )
                            )
                            .orElse(DataValue.nil())
                    )
                )
            )
            .toList();
        var servers = h.backends.stream()
            .map(
                b -> (DataValue) DataValue.object(
                    Map.of(
                        "server",
                        DataValue.string(
                            b.id.value().toString()
                        ),
                        "health",
                        DataValue.string(b.health.name())
                    )
                )
            )
            .toList();
        var data = new LinkedHashMap<String, DataValue>(
            Map.of(
                "node",
                DataValue.string(h.node.toString()),
                "incarnation",
                DataValue.string(h.incarnation.toString()),
                "started",
                DataValue.number(h.startedMillis),
                "sequence",
                DataValue.number(h.sequence),
                "role",
                DataValue.string(h.role.name()),
                "online",
                DataValue.bool(h.online),
                "lease",
                DataValue.number(h.lease.toMillis()),
                "players",
                DataValue.array(rows),
                "backends",
                DataValue.array(servers)
            )
        );
        if (fenced) {
            data.put("fence", DataValue.number(h.fencingEpoch));
        }
        return DataValue.object(data);
    }

    private static PresenceHeartbeat decode(DataValue value, boolean fenced) {
        var data = fields(
            value,
            fenced
                ? Set.of(
                    "node",
                    "incarnation",
                    "started",
                    "sequence",
                    "role",
                    "online",
                    "lease",
                    "players",
                    "backends",
                    "fence"
                )
                : Set.of(
                    "node",
                    "incarnation",
                    "started",
                    "sequence",
                    "role",
                    "online",
                    "lease",
                    "players",
                    "backends"
                )
        );
        long epoch = fenced ? Codecs.LONG.decode(data.get("fence")) : 0;
        if (fenced && epoch < 1) {
            throw new IllegalArgumentException("Positive presence fencing epoch required");
        }
        var players = new ArrayList<PlayerPresence>();
        for (var row : Codecs.list(Codecs.VALUE).decode(data.get("players"))) {
            var p = fields(row, Set.of("uuid", "name", "server"));
            players.add(
                new PlayerPresence(
                    new PlayerId(Codecs.UUID.decode(p.get("uuid"))),
                    Codecs.STRING.decode(p.get("name")),
                    Codecs.optional(Codecs.STRING)
                        .decode(p.get("server"))
                        .map(PresenceHeartbeat::server)
                )
            );
        }
        var backends = new ArrayList<BackendPresence>();
        for (var row : Codecs.list(Codecs.VALUE).decode(data.get("backends"))) {
            var b = fields(row, Set.of("server", "health"));
            backends.add(
                new BackendPresence(
                    server(Codecs.STRING.decode(b.get("server"))),
                    Codecs.enumeration(BackendDirectory.Health.class)
                        .decode(b.get("health"))
                )
            );
        }
        return new PresenceHeartbeat(
            NamespacedKey.parse(Codecs.STRING.decode(data.get("node"))),
            Codecs.UUID.decode(data.get("incarnation")),
            Codecs.LONG.decode(data.get("started")),
            Codecs.LONG.decode(data.get("sequence")),
            Codecs.enumeration(Role.class).decode(data.get("role")),
            Codecs.BOOLEAN.decode(data.get("online")),
            Duration.ofMillis(Codecs.LONG.decode(data.get("lease"))),
            players,
            backends,
            epoch
        );
    }

    private static Map<String, DataValue> fields(DataValue value, Set<String> expected) {
        var v = Codecs.OBJECT.decode(value).values();
        if (!v.keySet().equals(expected)) {
            throw new IllegalArgumentException("Presence schema mismatch");
        }
        return v;
    }

    private static ServerId server(String v) {
        return new ServerId(NamespacedKey.parse(v));
    }
}
