package me.blueslime.meteor.paper.extras.actions.list.packet;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import me.blueslime.meteor.paper.extras.runtime.MainThreadBridge;
import me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Both in-flight profile requests and fully converted packet item stacks are
 * cached. Fetches are never performed in timed animation callbacks.
 * Preload usernames during plugin initialization and await all futures before
 * enabling actions; dynamic names require asynchronous preparation.
 */
public final class PacketSkullTextureCache {
    private final Cache<String, CompletableFuture<String>> textures = Caffeine.newBuilder()
            .maximumSize(1024).expireAfterWrite(Duration.ofHours(2)).build();
    private final Cache<String, CompletableFuture<com.github.retrooper.packetevents.protocol.item.ItemStack>> packetItems = Caffeine.newBuilder()
            .maximumSize(1024).expireAfterAccess(Duration.ofHours(2)).build();

    public CompletableFuture<Void> preload(String input, MainThreadBridge bridge) {
        String key = normalized(input);
        CompletableFuture<com.github.retrooper.packetevents.protocol.item.ItemStack> load =
                packetItems.get(key, ignored -> resolveTexture(key, bridge)
                        .thenCompose(texture -> bridge.submit(() -> SpigotConversionUtil.fromBukkitItemStack(
                                makeItem(texture)), "packet-skull-packet-preload")));
        return load.whenComplete((ignored, error) -> {
            // Failed futures must not poison Caffeine for the entire TTL.
            if (error != null) packetItems.invalidate(key);
        }).thenAccept(ignored -> { });
    }

    public com.github.retrooper.packetevents.protocol.item.ItemStack packetHead(
            ExecutionContext context, String input) {
        String key = normalized(input);
        CompletableFuture<com.github.retrooper.packetevents.protocol.item.ItemStack> future =
                packetItems.get(key, ignored -> resolveTexture(key, context.mainThread())
                        .thenCompose(texture -> context.mainThread().submit(
                                () -> SpigotConversionUtil.fromBukkitItemStack(makeItem(texture)),
                                "packet-skull-packet")));
        // Blocking a virtual thread is acceptable for a dynamic skin. Blocking
        // the server thread while a Mojang request completes would deadlock or lag.
        if (!future.isDone() && Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Skull '" + input + "' is not preloaded. "
                    + "Call ActionService.preloadSkulls(...) and await completion BEFORE the animation.");
        }
        try {
            return future.join();
        } catch (CompletionException error) {
            packetItems.invalidate(key); // allow retry after transient Mojang failures
            throw new IllegalStateException("Unable to prepare skin " + input, error.getCause());
        }
    }

    /** Backwards-compatible Bukkit item path for external consumers. */
    public ItemStack head(ExecutionContext context, String input) {
        String texture = resolveTexture(normalized(input), context.mainThread()).join();
        return context.waitSync(() -> makeItem(texture));
    }

    private CompletableFuture<String> resolveTexture(String normalized, MainThreadBridge bridge) {
        if (normalized.startsWith("base64:")) {
            String encoded = normalized.substring("base64:".length());
            validate(encoded);
            return CompletableFuture.completedFuture(encoded);
        }
        String username = normalized.substring("player:".length());
        return textures.get(username, ignored -> bridge.submit(
                () -> Bukkit.createProfile(username), "packet-skull-profile")
                .thenCompose(PlayerProfile::update)
                .thenApply(profile -> {
                    String texture = profile.getProperties().stream()
                            .filter(property -> property.getName().equals("textures"))
                            .map(ProfileProperty::getValue)
                            .findFirst()
                            .orElseThrow(() -> new IllegalStateException("No skin for " + username));
                    validate(texture);
                    return texture;
                }).whenComplete((value, error) -> {
                    if (error != null) textures.invalidate(username);
                }));
    }

    private static String normalized(String input) {
        if (input == null || input.isBlank()) throw new IllegalArgumentException("Empty skull skin");
        String source = input.strip();
        String lower = source.toLowerCase(Locale.ROOT);
        for (String prefix : new String[]{"base64:", "texture:", "textures:", "skin:", "player:"}) {
            if (lower.startsWith(prefix)) {
                source = source.substring(prefix.length()).strip();
                break;
            }
        }
        return source.matches("[A-Za-z0-9_]{3,16}")
                ? "player:" + source.toLowerCase(Locale.ROOT)
                : "base64:" + source;
    }

    private static ItemStack makeItem(String base64) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        item.editMeta(SkullMeta.class, meta -> {
            UUID id = UUID.nameUUIDFromBytes(("meteor-packet-head:" + base64)
                    .getBytes(StandardCharsets.UTF_8));
            String name = "meteor_" + id.toString().replace("-", "").substring(0, 8);
            PlayerProfile profile = Bukkit.createProfileExact(id, name);
            profile.setProperty(new ProfileProperty("textures", base64));
            meta.setPlayerProfile(profile);
        });
        return item;
    }

    private static void validate(String value) {
        if (value.length() < 32 || value.length() > 16_384)
            throw new IllegalArgumentException("Invalid skull texture payload size");
        try {
            String json = new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
            if (!json.contains("\"textures\"") || !json.contains("\"SKIN\"")
                    || !json.contains("textures.minecraft.net"))
                throw new IllegalArgumentException("Missing Minecraft skin texture");
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Invalid skin Base64", error);
        }
    }

    public void clear() { textures.invalidateAll(); packetItems.invalidateAll(); }
    public long cachedUsernameCount() { return textures.estimatedSize(); }
    public long cachedPacketItemCount() { return packetItems.estimatedSize(); }
}
