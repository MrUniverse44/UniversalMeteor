package me.blueslime.meteor.bukkit.packetevents.status;

import com.github.retrooper.packetevents.event.*;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.status.server.WrapperStatusServerResponse;
import com.google.gson.*;
import me.blueslime.meteor.bukkit.packetevents.core.PacketEventsBridge;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.util.*;

/** Optional PacketEvents status-response path. No SDK player/world access from Netty ping. */
public final class PacketEventsStatus implements StatusPublisher, AutoCloseable {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:packetevents-status");
    private final boolean overrideProtocol;
    private final StatusRouter<JsonObject> router = new StatusRouter<>(PacketEventsStatus::prepare);

    public PacketEventsStatus(boolean overrideProtocol) {
        this.overrideProtocol = overrideProtocol;
    }

    @Override
    public StatusCapabilities capabilities() {
        var fields = EnumSet.of(
            StatusCapabilities.Field.DESCRIPTION,
            StatusCapabilities.Field.VERSION_NAME,
            StatusCapabilities.Field.ONLINE,
            StatusCapabilities.Field.MAX,
            StatusCapabilities.Field.SAMPLE,
            StatusCapabilities.Field.ICON
        );
        if (overrideProtocol) {
            fields.add(StatusCapabilities.Field.VERSION_PROTOCOL);
        }
        return new StatusCapabilities(
            fields,
            Set.of(StatusCapabilities.RequestField.PROTOCOL),
            StatusCapabilities.MissingFieldPolicy.HIDE_OR_REMOVE,
            StatusCapabilities.MissingFieldPolicy.HIDE_OR_REMOVE,
            true
        );
    }

    public boolean publish(StatusRules rules) throws Exception {
        return router.replace(rules);
    }

    public HostFeature feature() {
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                final PingGate gate = new PingGate();
                AutoCloseable listener;
                me.blueslime.meteor.container.api.RegistrationHandle<StatusPublisher> registration;

                public void start() {
                    registration = ctx.services()
                        .register(
                            StatusPublisher.class,
                            PacketEventsStatus.this
                        );
                    listener = PacketEventsBridge.listen(
                        new PacketListenerAbstract(
                            PacketListenerPriority.NORMAL
                        ) {
                            @Override
                            public void onPacketSend(
                                PacketSendEvent event
                            ) {
                                if (event.getPacketType() != PacketType.Status.Server.RESPONSE
                                    || event.isCancelled()) {
                                    return;
                                }
                                gate.run(
                                    () -> router.select(
                                        new StatusRequest(
                                            "",
                                            OptionalInt
                                                .of(
                                                    event.getClientVersion()
                                                        .getProtocolVersion()
                                                ),
                                            Optional
                                                .empty()
                                        )
                                    )
                                        .ifPresent(
                                            p -> {
                                                var wrapper = new WrapperStatusServerResponse(
                                                    event
                                                );
                                                wrapper
                                                    .setComponent(
                                                        merge(
                                                            wrapper
                                                                .getComponent(),
                                                            p
                                                                .nativePresentation(),
                                                            overrideProtocol,
                                                            p.snapshot()
                                                                .fields()
                                                        )
                                                    );
                                                event
                                                    .markForReEncode(
                                                        true
                                                    );
                                            }
                                        )
                                );
                            }
                        }
                    );
                }

                public void quiesce() throws Exception {
                    gate.seal();
                    if (listener != null) {
                        listener.close();
                        listener = null;
                    }
                    if (!gate.drain(ctx.options().drainTimeout())) {
                        throw new IllegalStateException(
                            "PacketEvents callbacks outstanding"
                        );
                    }
                }

                public void close() throws Exception {
                    quiesce();
                    PacketEventsStatus.this.close();
                    if (registration != null) {
                        registration.close();
                    }
                }
            },
            PacketEventsBridge.ID
        );
    }

    static JsonObject prepare(StatusSnapshot s) throws Exception {
        var root = new JsonObject();
        var description = new JsonObject();
        description.addProperty("text", "");
        var extra = new JsonArray();
        for (var span : s.description().spans()) {
            var t = new JsonObject();
            t.addProperty("text", span.content());
            if (span.style().rgb() != null) {
                t.addProperty("color", String.format(Locale.ROOT, "#%06x", span.style().rgb()));
            }
            for (var d : me.blueslime.meteor.text.api.Text.Decoration.values()) {
                t.addProperty(
                    d.name().toLowerCase(Locale.ROOT),
                    span.style().decorations().contains(d)
                );
            }
            extra.add(t);
        }
        description.add("extra", extra);
        root.add("description", description);
        var v = new JsonObject();
        v.addProperty("name", s.version().name());
        v.addProperty("protocol", s.version().protocol());
        root.add("version", v);
        if (s.players().isPresent()) {
            var p = s.players().orElseThrow();
            var players = new JsonObject();
            players.addProperty("online", p.online());
            players.addProperty("max", p.max());
            var sample = new JsonArray();
            for (var x : p.sample()) {
                var e = new JsonObject();
                e.addProperty("name", x.name());
                e.addProperty("id", x.id().value().toString());
                sample.add(e);
            }
            players.add("sample", sample);
            root.add("players", players);
        }
        if (s.icon().isPresent()) {
            StatusIcons.decode(s.icon().orElseThrow());
            root.addProperty("favicon", s.icon().orElseThrow().dataUri());
        }
        return root;
    }

    static JsonObject merge(JsonObject original, JsonObject prepared, boolean override) {
        return merge(original, prepared, override, StatusFields.DEFAULT);
    }

    static JsonObject merge(
        JsonObject original,
        JsonObject prepared,
        boolean override,
        StatusFields fields
    ) {
        JsonObject result = original.deepCopy();
        if (fields.description()) {
            copyField(result, prepared, "description");
        }
        if (fields.players() != StatusFields.OptionalField.PRESERVE) {
            copyField(result, prepared, "players");
        }
        if (fields.icon() != StatusFields.OptionalField.PRESERVE) {
            copyField(result, prepared, "favicon");
        }
        if (fields.versionName() || override && fields.protocol()) {
            JsonObject version = result.has("version") && result.get("version").isJsonObject()
                ? result.getAsJsonObject("version")
                : new JsonObject();
            JsonObject update = prepared.getAsJsonObject("version");
            if (fields.versionName()) {
                copyField(version, update, "name");
            }
            if (fields.protocol() && (override || !version.has("protocol"))) {
                copyField(version, update, "protocol");
            }
            result.add("version", version);
        }
        return result;
    }

    private static void copyField(JsonObject target, JsonObject source, String field) {
        if (source.has(field)) {
            target.add(field, source.get(field).deepCopy());
        } else {
            target.remove(field);
        }
    }

    public void close() {
        router.close();
    }
}
