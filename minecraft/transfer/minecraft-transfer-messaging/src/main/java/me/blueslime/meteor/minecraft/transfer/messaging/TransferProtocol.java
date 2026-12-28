package me.blueslime.meteor.minecraft.transfer.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.RequestTopic;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.status.api.ServerEndpoint;
import me.blueslime.meteor.minecraft.transfer.api.*;
import me.blueslime.meteor.serialization.api.*;
import java.util.*;

/** Versioned neutral transfer messages. The grant is opaque and single-use. */
public final class TransferProtocol {
    private TransferProtocol() {}

    public record GrantRequest(
        PlayerId player,
        ServerId source,
        UUID sourceSession
    ) {}

    public record GrantReply(
        TransferService.Status status,
        Optional<UUID> grant
    ) {
        public GrantReply {
            Objects.requireNonNull(status);
            Objects.requireNonNull(grant);
            if (grant.isPresent() != (status == TransferService.Status.REQUESTED)) {
                throw new IllegalArgumentException("Grant status mismatch");
            }
        }
    }

    public record MoveRequest(
        UUID requestId,
        PlayerId player,
        ServerId source,
        UUID sourceSession,
        UUID grant,
        TransferRequest.Target target
    ) {}

    public record MoveReply(
        UUID requestId,
        TransferService.Result result
    ) {}

    public record ReceiptQuery(
        UUID requestId,
        PlayerId player,
        ServerId source,
        UUID sourceSession,
        TransferRequest.Target target
    ) {}

    public static final RequestTopic<GrantRequest, GrantReply> GRANT = new RequestTopic<>(
        NamespacedKey.parse("meteor:transfer/grant"),
        1,
        Codec.of(
            r -> DataValue.object(
                Map.of(
                    "player",
                    uuid(r.player().value()),
                    "source",
                    server(r.source()),
                    "session",
                    uuid(r.sourceSession())
                )
            ),
            v -> {
                var m = fields(v, "player", "source", "session");
                return new GrantRequest(
                    player(m.get("player")),
                    server(m.get("source")),
                    Codecs.UUID.decode(m.get("session"))
                );
            }
        ),
        Codec.of(
            r -> DataValue.object(
                Map.of(
                    "status",
                    status(r.status()),
                    "grant",
                    Codecs.optional(Codecs.UUID)
                        .encode(r.grant())
                )
            ),
            v -> {
                var m = fields(v, "status", "grant");
                return new GrantReply(
                    status(m.get("status")),
                    Codecs.optional(Codecs.UUID).decode(m.get("grant"))
                );
            }
        )
    );
    public static final RequestTopic<MoveRequest, MoveReply> MOVE = new RequestTopic<>(
        NamespacedKey.parse("meteor:transfer/move"),
        1,
        Codec.of(
            r -> DataValue.object(
                Map.of(
                    "request",
                    uuid(r.requestId()),
                    "player",
                    uuid(r.player().value()),
                    "source",
                    server(r.source()),
                    "session",
                    uuid(r.sourceSession()),
                    "grant",
                    uuid(r.grant()),
                    "target",
                    target(r.target())
                )
            ),
            v -> {
                var m = fields(
                    v,
                    "request",
                    "player",
                    "source",
                    "session",
                    "grant",
                    "target"
                );
                return new MoveRequest(
                    Codecs.UUID.decode(m.get("request")),
                    player(m.get("player")),
                    server(m.get("source")),
                    Codecs.UUID.decode(m.get("session")),
                    Codecs.UUID.decode(m.get("grant")),
                    target(m.get("target"))
                );
            }
        ),
        Codec.of(
            r -> DataValue.object(
                Map.of(
                    "request",
                    uuid(r.requestId()),
                    "status",
                    status(r.result().status()),
                    "detail",
                    DataValue.string(r.result().detail())
                )
            ),
            v -> {
                var m = fields(v, "request", "status", "detail");
                String detail = Codecs.STRING.decode(m.get("detail"));
                if (detail.length() > 1024) {
                    throw new IllegalArgumentException("Transfer detail too long");
                }
                return new MoveReply(
                    Codecs.UUID.decode(m.get("request")),
                    new TransferService.Result(
                        status(m.get("status")),
                        detail
                    )
                );
            }
        )
    );
    public static final RequestTopic<ReceiptQuery, Optional<MoveReply>> RECEIPT = new RequestTopic<>(
        NamespacedKey.parse("meteor:transfer/receipt"),
        1,
        Codec.of(
            r -> DataValue.object(
                Map.of(
                    "request",
                    uuid(r.requestId()),
                    "player",
                    uuid(r.player().value()),
                    "source",
                    server(r.source()),
                    "session",
                    uuid(r.sourceSession()),
                    "target",
                    target(r.target())
                )
            ),
            v -> {
                var m = fields(
                    v,
                    "request",
                    "player",
                    "source",
                    "session",
                    "target"
                );
                return new ReceiptQuery(
                    Codecs.UUID.decode(m.get("request")),
                    player(m.get("player")),
                    server(m.get("source")),
                    Codecs.UUID.decode(m.get("session")),
                    target(m.get("target"))
                );
            }
        ),
        Codecs.optional(MOVE.reply())
    );

    private static DataValue uuid(UUID value) {
        return Codecs.UUID.encode(value);
    }

    private static PlayerId player(DataValue value) {
        return new PlayerId(Codecs.UUID.decode(value));
    }

    private static DataValue server(ServerId value) {
        return DataValue.string(value.value().toString());
    }

    private static ServerId server(DataValue value) {
        return new ServerId(NamespacedKey.parse(Codecs.STRING.decode(value)));
    }

    private static DataValue status(TransferService.Status value) {
        return DataValue.string(value.name());
    }

    private static TransferService.Status status(DataValue value) {
        return Codecs.enumeration(TransferService.Status.class).decode(value);
    }

    private static Map<String, DataValue> fields(DataValue wire, String... names) {
        var m = Codecs.OBJECT.decode(wire).values();
        if (!m.keySet().equals(Set.of(names))) {
            throw new IllegalArgumentException("Transfer protocol schema");
        }
        return m;
    }

    private static DataValue target(TransferRequest.Target value) {
        return switch (value) {
        case TransferRequest.Backend backend ->
            DataValue.object(
                Map.of(
                    "kind",
                    DataValue.string("backend"),
                    "server",
                    server(backend.server())
                )
            );
        case TransferRequest.Direct direct ->
            DataValue.object(
                Map.of(
                    "kind",
                    DataValue.string("direct"),
                    "host",
                    DataValue.string(direct.endpoint().host()),
                    "port",
                    DataValue.number(direct.endpoint().port())
                )
            );
        };
    }

    private static TransferRequest.Target target(DataValue wire) {
        var data = Codecs.OBJECT.decode(wire).values();
        return switch (Codecs.STRING.decode(data.get("kind"))) {
        case "backend" -> {
            var m = fields(wire, "kind", "server");
            yield new TransferRequest.Backend(server(m.get("server")));
        }
        case "direct" -> {
            var m = fields(wire, "kind", "host", "port");
            yield new TransferRequest.Direct(
                new ServerEndpoint(
                    Codecs.STRING.decode(m.get("host")),
                    Codecs.INT.decode(m.get("port"))
                )
            );
        }
        default -> throw new IllegalArgumentException("Unknown transfer target");
        };
    }
}
