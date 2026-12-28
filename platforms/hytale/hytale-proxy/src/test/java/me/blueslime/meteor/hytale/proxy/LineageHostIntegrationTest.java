package me.blueslime.meteor.hytale.proxy;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import ru.hytalemodding.lineage.api.mod.*;
import ru.hytalemodding.lineage.api.player.*;
import ru.hytalemodding.lineage.api.backend.*;
import ru.hytalemodding.lineage.api.command.*;
import ru.hytalemodding.lineage.api.event.*;
import ru.hytalemodding.lineage.api.event.player.*;
import ru.hytalemodding.lineage.api.permission.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import java.nio.file.Path;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class LineageHostIntegrationTest {
    @TempDir
    Path root;

    static final class NativePlayer implements ProxyPlayer, CommandSender {
        final UUID id;
        final List<String> messages = new ArrayList<>(), transfers = new ArrayList<>();

        NativePlayer(UUID id) {
            this.id = id;
        }

        public UUID getId() {
            return id;
        }

        public String getUsername() {
            return "player";
        }

        public String getName() {
            return "player";
        }

        public PlayerState getState() {
            return PlayerState.PLAYING;
        }

        public String getBackendId() {
            return "lobby";
        }

        public SenderType getType() {
            return SenderType.PLAYER;
        }

        public void transferTo(String backend) {
            transfers.add(backend);
        }

        public void disconnect(String reason) {}

        public void sendMessage(String message) {
            messages.add(message);
        }
    }

    @SuppressWarnings("unchecked")
    static <T> T port(
        Class<T> type,
        java.util.function.BiFunction<String, Object[], Object> actions
    ) {
        return (T) Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] { type },
            (p, m, a) -> actions.apply(m.getName(), a)
        );
    }

    @Test
    void publicSdkLifecycleCommandPermissionTransferAndReconnectFence() {
        UUID id = UUID.randomUUID();
        var first = new NativePlayer(id);
        var current = new AtomicReference<>(first);
        var listener = new AtomicReference<LineagePresence>();
        var registry = new HashMap<String, Command>();
        var permitted = new AtomicBoolean(true);
        var grants = Set.of(
            ModCapability.PLAYERS,
            ModCapability.BACKENDS,
            ModCapability.COMMANDS,
            ModCapability.PERMISSIONS,
            ModCapability.ROUTING,
            ModCapability.MESSAGING
        );
        var info = new ModInfo(
            "meteor",
            "Meteor",
            "4.0.0",
            "0.4.0",
            List.of(),
            "",
            List.of(),
            List.of(),
            grants,
            "",
            ""
        );
        PlayerManager players = port(
            PlayerManager.class,
            (m, a) -> switch (m) {
            case "all" -> List.of(current.get());
            case "get", "getByName" -> current.get();
            default -> throw new AssertionError(m);
            }
        );
        var backend = new BackendInfo("lobby", "localhost", 5520);
        BackendRegistry backends = port(
            BackendRegistry.class,
            (m, a) -> switch (m) {
            case "all" -> List.of(backend);
            case "get" -> "lobby".equals(a[0]) ? backend : null;
            default -> throw new AssertionError(m);
            }
        );
        EventBus events = port(
            EventBus.class,
            (m, a) -> {
                switch (m) {
                case "register" -> listener.set((LineagePresence) a[0]);
                case "unregister" ->
                    listener.compareAndSet((LineagePresence) a[0], null);
                default -> throw new AssertionError(m);
                }
                return null;
            }
        );
        CommandRegistry commands = port(
            CommandRegistry.class,
            (m, a) -> switch (m) {
            case "register" -> {
                var c = (Command) a[0];
                registry.put(c.getName(), c);
                registry.put("meteor:" + c.getName(), c);
                yield null;
            }
            case "unregister" -> {
                var removed = registry.remove(a[0]);
                registry.values().removeIf(c -> c == removed);
                yield null;
            }
            case "get" -> registry.get(a[0]);
            default -> throw new AssertionError(m);
            }
        );
        PermissionChecker permissions = (sender, permission) -> permitted.get();
        ModContext mod = port(
            ModContext.class,
            (m, a) -> switch (m) {
            case "getModInfo" -> info;
            case "getCapabilities" -> grants;
            case "getLogger" -> LoggerFactory.getLogger("lineage-test");
            case "getDataDirectory" -> root;
            case "getPlayers" -> players;
            case "getBackends" -> backends;
            case "getEventBus" -> events;
            case "getCommandRegistry" -> commands;
            case "getPermissionChecker" -> permissions;
            default -> throw new AssertionError(m);
            }
        );
        try (var host = LineageCore.builder(
            mod,
            "0.4.0",
            MeteorIdentity.of("test:lineage", "1.0.0"),
            () -> true,
            () -> true,
            SchedulerLimits.of(16, 8),
            Set.of("lobby"),
            sender -> sender instanceof ProxyPlayer p
                ? Optional.of(p)
                : Optional.empty()
        )
            .build()) {
            host.start();
            var services = host.context().services();
            var presence = services.require(LineagePresence.class);
            var network = services.require(LineageNetwork.class);
            var runtime = services.require(CommandService.class);
            UUID token = presence.snapshot().players().get(id).session();
            try (var scope = runtime.openScope(NamespacedKey.parse("test:owner"))) {
                scope.register(
                    new CommandDefinition(
                        NamespacedKey.parse("test:ping"),
                        CommandNode.literal("ping")
                            .permission("test.use")
                            .executes(
                                CommandExecution.caller(),
                                ctx -> CommandResult.success("pong")
                            )
                            .build()
                    )
                );
                var command = registry.get("meteor");
                assertNotNull(command);
                var ctx = port(
                    ru.hytalemodding.lineage.api.command.CommandContext.class,
                    (m, a) -> switch (m) {
                    case "getSender" -> first;
                    case "getInput" -> "meteor ping";
                    default -> throw new AssertionError(m);
                    }
                );
                command.execute(ctx);
                assertEquals(List.of("pong"), first.messages);
                permitted.set(false);
                command.execute(ctx);
                assertNotEquals("pong", first.messages.getLast());
                permitted.set(true);
                assertTrue(network.transfer(id, token, "lobby"));
                assertEquals(List.of("lobby"), first.transfers);
                assertThrows(
                    SecurityException.class,
                    () -> network.transfer(id, token, "not-allowed")
                );
                var second = new NativePlayer(id);
                current.set(second);
                listener.get().authenticated(new PlayerAuthenticatedEvent(second, "lobby"));
                listener.get().disconnected(new PlayerDisconnectEvent(first, "old"));
                UUID fresh = presence.snapshot().players().get(id).session();
                assertNotEquals(token, fresh);
                assertFalse(network.message(id, token, "old"));
                assertTrue(network.message(id, fresh, "new"));
                assertEquals(List.of("new"), second.messages);
            }
        }
        assertTrue(registry.isEmpty());
        assertNull(listener.get());
    }
}
