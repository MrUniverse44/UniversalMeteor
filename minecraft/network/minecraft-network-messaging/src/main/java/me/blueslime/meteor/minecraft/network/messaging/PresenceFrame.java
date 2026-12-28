package me.blueslime.meteor.minecraft.network.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.MessageTopic;
import me.blueslime.meteor.serialization.api.*;

import java.util.*;

/**
 * One part of a full presence snapshot. Receivers never publish a partial snapshot. The original
 * heartbeat topic remains available for small, single-message snapshots.
 */
public record PresenceFrame(
    int part,
    int parts,
    PresenceHeartbeat fragment
) {
    public static final int MAX_PARTS = 1024;
    private static final int MAX_ROWS = 4096;
    private static final int HEADER_BUDGET = 2048;

    public PresenceFrame {
        Objects.requireNonNull(fragment);
        if (parts < 2
            || parts > MAX_PARTS
            || part < 0
            || part >= parts
            || !fragment.online()
            || fragment.players().isEmpty() && fragment.backends().isEmpty()
            || fragment.players().size() + fragment.backends().size() > MAX_ROWS) {
            throw new IllegalArgumentException("Invalid presence snapshot part");
        }
    }

    public static final MessageTopic<PresenceFrame> TOPIC = topic(PresenceHeartbeat.TOPIC, 1);
    public static final MessageTopic<PresenceFrame> FENCED_TOPIC = topic(PresenceHeartbeat.FENCED_TOPIC, 2);

    private static MessageTopic<PresenceFrame> topic(
        MessageTopic<PresenceHeartbeat> heartbeat,
        int version
    ) {
        return new MessageTopic<>(
            NamespacedKey.parse("meteor:presence/frame"),
            version,
            Codec.of(
                frame -> DataValue.object(
                    Map.of(
                        "part",
                        DataValue.number(frame.part),
                        "parts",
                        DataValue.number(frame.parts),
                        "fragment",
                        heartbeat.codec().encode(frame.fragment)
                    )
                ),
                value -> {
                    var fields = Codecs.OBJECT.decode(value).values();
                    if (!fields.keySet().equals(Set.of("part", "parts", "fragment"))) {
                        throw new IllegalArgumentException(
                            "Unexpected presence frame schema"
                        );
                    }
                    return new PresenceFrame(
                        Codecs.INT.decode(fields.get("part")),
                        Codecs.INT.decode(fields.get("parts")),
                        heartbeat.codec().decode(fields.get("fragment"))
                    );
                }
            )
        );
    }

    private record Slice(
        List<PresenceHeartbeat.PlayerPresence> players,
        List<PresenceHeartbeat.BackendPresence> backends
    ) {}

    private static int bytes(PresenceHeartbeat.PlayerPresence row) {
        // JSON escapes need at most six bytes per UTF-16 code unit. Namespaced IDs are ASCII.
        return 128
            + row.name().length() * 6
            + row.server().map(id -> id.value().toString().length()).orElse(0);
    }

    private static int bytes(PresenceHeartbeat.BackendPresence row) {
        return 96 + row.id().value().toString().length();
    }

    /** Empty result means the unfragmented heartbeat is within the conservative bounds. */
    public static List<PresenceFrame> split(PresenceHeartbeat heartbeat, int wireLimit) {
        Objects.requireNonNull(heartbeat);
        if (wireLimit < 4096) {
            throw new IllegalArgumentException("Presence needs at least 4096 wire bytes");
        }
        int budget = Math.min(wireLimit, 1_048_576) - HEADER_BUDGET;
        if (!heartbeat.online()) {
            return List.of();
        }
        var slices = new ArrayList<Slice>();
        var players = new ArrayList<PresenceHeartbeat.PlayerPresence>();
        var backends = new ArrayList<PresenceHeartbeat.BackendPresence>();
        int used = 0;
        for (var row : heartbeat.players()) {
            int bytes = bytes(row);
            if (bytes > budget) {
                throw new IllegalArgumentException("Player presence row exceeds wire limit");
            }
            if (used + bytes > budget || players.size() + backends.size() >= MAX_ROWS) {
                slices.add(new Slice(players, backends));
                players = new ArrayList<>();
                backends = new ArrayList<>();
                used = 0;
            }
            players.add(row);
            used += bytes;
        }
        for (var row : heartbeat.backends()) {
            int bytes = bytes(row);
            if (bytes > budget) {
                throw new IllegalArgumentException("Backend presence row exceeds wire limit");
            }
            if (used + bytes > budget || players.size() + backends.size() >= MAX_ROWS) {
                slices.add(new Slice(players, backends));
                players = new ArrayList<>();
                backends = new ArrayList<>();
                used = 0;
            }
            backends.add(row);
            used += bytes;
        }
        if (slices.isEmpty()) {
            return List.of();
        }
        if (!players.isEmpty() || !backends.isEmpty()) {
            slices.add(new Slice(players, backends));
        }
        if (slices.size() > MAX_PARTS) {
            throw new IllegalArgumentException("Presence snapshot exceeds frame count");
        }
        var result = new ArrayList<PresenceFrame>(slices.size());
        for (int i = 0; i < slices.size(); i++) {
            var slice = slices.get(i);
            result.add(
                new PresenceFrame(
                    i,
                    slices.size(),
                    new PresenceHeartbeat(
                        heartbeat.node(),
                        heartbeat.incarnation(),
                        heartbeat.startedMillis(),
                        heartbeat.sequence(),
                        heartbeat.role(),
                        true,
                        heartbeat.lease(),
                        slice.players(),
                        slice.backends(),
                        heartbeat.fencingEpoch()
                    )
                )
            );
        }
        return List.copyOf(result);
    }
}
