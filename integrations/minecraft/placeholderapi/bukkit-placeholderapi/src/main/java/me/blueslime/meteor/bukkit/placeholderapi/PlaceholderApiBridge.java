package me.blueslime.meteor.bukkit.placeholderapi;

import me.blueslime.meteor.placeholders.api.*;
import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Explicit cached CALLER providers. Never run expansions from ping or a virtual worker. */
public final class PlaceholderApiBridge {
    @FunctionalInterface
    public interface OwnedPlayer {
        /**
         * Return the player only on a verified owning region/caller. Never resolve a world or
         * offline profile.
         */
        Optional<Player> resolve(UUID player);
    }

    private PlaceholderApiBridge() {}

    public static PlaceholderDefinition player(
        Plugin plugin,
        String id,
        String token,
        Duration ttl,
        Duration stale,
        String fallback
    ) {
        Objects.requireNonNull(plugin);
        return playerOwned(
            plugin,
            id,
            token,
            ttl,
            stale,
            fallback,
            idValue -> {
                if (!plugin.getServer().isPrimaryThread()) {
                    throw new IllegalStateException("Classic primary-thread affinity required");
                }
                return Optional.ofNullable(plugin.getServer().getPlayer(idValue));
            }
        );
    }

    /**
     * Explicit player ownership route for Folia-compatible expansions. The integration supplies a
     * resolver from its entity scheduler/port and must ensure the expansion itself supports Folia.
     */
    public static PlaceholderDefinition playerOwned(
        Plugin plugin,
        String id,
        String token,
        Duration ttl,
        Duration stale,
        String fallback,
        OwnedPlayer player
    ) {
        Objects.requireNonNull(plugin);
        Objects.requireNonNull(player);
        validateToken(token);
        return new PlaceholderDefinition(
            id,
            PlaceholderDefinition.Scope.PLAYER,
            PlaceholderDefinition.Affinity.CALLER,
            ttl,
            stale,
            fallback,
            ctx -> {
                var nativePlayer = player.resolve(ctx.player().orElseThrow());
                if (nativePlayer.isEmpty() || !nativePlayer.orElseThrow().isOnline()) {
                    return fallback;
                }
                ensureEnabled(plugin);
                return resolve(nativePlayer.orElseThrow(), token, fallback);
            }
        );
    }

    /** Server-global expansion. No live player, inventory or offline lookup performed. */
    public static PlaceholderDefinition server(
        Plugin plugin,
        String id,
        String token,
        Duration ttl,
        Duration stale,
        String fallback
    ) {
        return global(
            plugin,
            id,
            token,
            ttl,
            stale,
            fallback,
            PlaceholderDefinition.Scope.SERVER,
            () -> plugin.getServer().isPrimaryThread()
        );
    }

    /**
     * Select a verified global lane. Only use expansions safe with null player and that platform.
     */
    public static PlaceholderDefinition global(
        Plugin plugin,
        String id,
        String token,
        Duration ttl,
        Duration stale,
        String fallback,
        PlaceholderDefinition.Scope scope,
        BooleanSupplier affinity
    ) {
        Objects.requireNonNull(plugin);
        Objects.requireNonNull(affinity);
        if (scope != PlaceholderDefinition.Scope.SERVER
            && scope != PlaceholderDefinition.Scope.STATIC
            && scope != PlaceholderDefinition.Scope.NETWORK) {
            throw new IllegalArgumentException(
                "Global expansion requires server, network or static cache scope"
            );
        }
        validateToken(token);
        return new PlaceholderDefinition(
            id,
            scope,
            PlaceholderDefinition.Affinity.CALLER,
            ttl,
            stale,
            fallback,
            ctx -> {
                if (!affinity.getAsBoolean()) {
                    throw new IllegalStateException("Global placeholder affinity required");
                }
                ensureEnabled(plugin);
                return resolve(null, token, fallback);
            }
        );
    }

    private static String resolve(OfflinePlayer player, String token, String fallback) {
        String result = PlaceholderAPI.setPlaceholders(player, token);
        return token.equals(result) ? fallback : result;
    }

    private static void validateToken(String token) {
        if (!Objects.requireNonNull(token).matches("%[^%\\r\\n]{1,256}%")) {
            throw new IllegalArgumentException("One explicit PlaceholderAPI token required");
        }
    }

    private static void ensureEnabled(Plugin plugin) {
        if (!plugin.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            throw new IllegalStateException("PlaceholderAPI not enabled");
        }
    }
}
