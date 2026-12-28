package me.blueslime.meteor.bukkit.commands;

import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.plugin.Plugin;
import java.lang.reflect.*;
import java.util.*;

/**
 * Optional runtime-specific Spigot registration port. Resolved and validated only during bootstrap,
 * not per command. Bukkit's SDK does not expose a dynamic map getter or exact unregister operation.
 * unsupported layouts fail closed to gateway.
 */
final class BukkitCommandMapAccess {
    final CommandMap map;
    final Map<String, Command> labels;
    private final Runnable synchronize;

    BukkitCommandMapAccess(CommandMap map, Map<String, Command> labels, Runnable synchronize) {
        this.map = Objects.requireNonNull(map);
        this.labels = Objects.requireNonNull(labels);
        this.synchronize = Objects.requireNonNull(synchronize);
    }

    @SuppressWarnings("unchecked")
    static Optional<BukkitCommandMapAccess> discover(Plugin plugin) {
        if (!plugin.getServer().isPrimaryThread()) {
            throw new IllegalStateException(
                "Command map discovery requires classic primary thread"
            );
        }
        Object server = plugin.getServer();
        try {
            // CraftServer exposes getCommandMap at runtime on supported classic server layouts.
            Method getter = server.getClass().getMethod("getCommandMap");
            Object found = getter.invoke(server);
            if (!(found instanceof SimpleCommandMap map)) {
                return Optional.empty();
            }
            Map<String, Command> known = null;
            try {
                Object view = map.getClass().getMethod("getKnownCommands").invoke(map);
                if (view instanceof Map<?, ?>) {
                    known = (Map<String, Command>) view;
                }
            } catch (NoSuchMethodException ignored) {
                // Exact Spigot SDK-owned field, never guessed internal NMS names.
                Field field = SimpleCommandMap.class.getDeclaredField("knownCommands");
                if (!field.trySetAccessible()) {
                    return Optional.empty();
                }
                Object view = field.get(map);
                if (view instanceof Map<?, ?>) {
                    known = (Map<String, Command>) view;
                }
            }
            if (known == null) {
                return Optional.empty();
            }
            Runnable refresh = () -> {};
            try {
                Method method = server.getClass().getMethod("syncCommands");
                refresh = () -> {
                    try {
                        method.invoke(server);
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(
                            "Native client command synchronization failed",
                            e
                        );
                    }
                };
            } catch (NoSuchMethodException ignored) {}
            return Optional.of(new BukkitCommandMapAccess(map, known, refresh));
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return Optional.empty();
        }
    }

    boolean clearToRegister(String fallback, Collection<String> names) {
        for (String name : names) {
            if (map.getCommand(name) != null || map.getCommand(fallback + ":" + name) != null) {
                return false;
            }
        }
        return true;
    }

    boolean register(String fallback, Command command, Collection<String> names) {
        if (!clearToRegister(fallback, names)) {
            return false;
        }
        boolean success = false;
        try {
            if (!map.register(fallback, command)) {
                return false;
            }
            if (names.stream().anyMatch(name -> map.getCommand(name) != command)) {
                return false;
            }
            success = true;
            return true;
        } finally {
            if (!success) {
                remove(command);
            }
        }
    }

    void remove(Command command) {
        labels.entrySet().removeIf(entry -> entry.getValue() == command);
        if (command.isRegistered()) {
            command.unregister(map);
        }
    }

    void synchronize() {
        synchronize.run();
    }
}
