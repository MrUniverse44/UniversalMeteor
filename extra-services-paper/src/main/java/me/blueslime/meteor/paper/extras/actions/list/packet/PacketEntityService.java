package me.blueslime.meteor.paper.extras.actions.list.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import me.blueslime.meteor.paper.extras.runtime.context.ContextKeys;
import me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext;
import me.blueslime.meteor.paper.extras.runtime.context.LocationSnapshot;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Packet-only entities: no Bukkit entities are created, and the viewer set is
 * fixed at spawn time. The action context owns their aliases, while this
 * service owns their lifetime and unconditionally cleans up on shutdown.
 */
public final class PacketEntityService implements Listener {

    private static final String PREFIX = "meteor:packet-entity:";
    private static final String START = "meteor:packet-actions-start";
    private static final int MAX_ENTITIES = 4096;
    private static final int MAX_PENDING = 8192;

    private final JavaPlugin plugin;
    private final ExecutorService executor;
    private final ScheduledThreadPoolExecutor scheduler;
    private final PacketSkullTextureCache textures;
    private final Semaphore entitySlots = new Semaphore(MAX_ENTITIES);
    private final AtomicInteger nextEntityId = new AtomicInteger(1_900_000_000);
    private final AtomicInteger pending = new AtomicInteger();
    private final ConcurrentHashMap<Integer, VirtualEntity> entities = new ConcurrentHashMap<>();
    private final AtomicBoolean active = new AtomicBoolean(true);
    private final AtomicBoolean listenerRegistered = new AtomicBoolean();

    public PacketEntityService(JavaPlugin plugin, ExecutorService executor) {
        this.plugin = Objects.requireNonNull(plugin);
        this.executor = Objects.requireNonNull(executor);
        this.textures = new PacketSkullTextureCache();
        this.scheduler = new ScheduledThreadPoolExecutor(1,
                Thread.ofVirtual().name("meteor-packet-timer-", 0).factory());
        this.scheduler.setRemoveOnCancelPolicy(true);
    }

    public void start() {
        if (listenerRegistered.compareAndSet(false, true)) {
            Bukkit.getPluginManager().registerEvents(this, plugin);
        }
    }

    public PacketSkullTextureCache textures() {
        return textures;
    }

    /** Delays are measured from the first packet action of this context. */
    public void schedule(ExecutionContext context, Duration after, Runnable operation) {
        Objects.requireNonNull(after, "after");
        context.cancellation().throwIfCancelled();
        if (!active.get()) {
            throw new RejectedExecutionException("PacketEntityService is stopped");
        }
        long started = startNanos(context);
        if (after.isNegative()) {
            throw new IllegalArgumentException("after cannot be negative");
        }
        long target;
        try {
            target = Math.addExact(started, after.toNanos());
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Delay is too large", ex);
        }
        long delay = Math.max(0, target - System.nanoTime());
        if (delay == 0) {
            operation.run();
            return;
        }
        if (pending.incrementAndGet() > MAX_PENDING) {
            pending.decrementAndGet();
            throw new RejectedExecutionException("Too many pending packet animations");
        }
        try {
            scheduler.schedule(() -> {
                pending.decrementAndGet();
                if (!active.get() || context.cancellation().isCancelled()) return;
                try {
                    executor.execute(() -> {
                        if (!active.get() || context.cancellation().isCancelled()) return;
                        try {
                            operation.run();
                        } catch (Throwable error) {
                            plugin.getLogger().log(Level.WARNING, "Delayed packet action failed", error);
                        }
                    });
                } catch (RejectedExecutionException ignored) {
                    // Module already stopped.
                }
            }, delay, TimeUnit.NANOSECONDS);
        } catch (RuntimeException exception) {
            pending.decrementAndGet();
            throw exception;
        }
    }

    private long startNanos(ExecutionContext context) {
        synchronized (context.scope()) {
            Long start = context.scope().get(START, Long.class);
            if (start != null) return start;
            long now = System.nanoTime();
            context.scope().set(START, now);
            return now;
        }
    }

    public VirtualEntity create(ExecutionContext context, String alias, String name,
                                LocationSnapshot position, String audience, double radius,
                                double verticalRadius, boolean async, Duration ttl) {
        if (!active.get()) throw new IllegalStateException("Service is stopped");
        if (alias == null || alias.isBlank()) throw new IllegalArgumentException("Entity alias is empty");
        if (context.scope().contains(PREFIX + alias)) {
            VirtualEntity old = context.scope().get(PREFIX + alias, VirtualEntity.class);
            if (old != null && !old.destroyed.get()) {
                throw new IllegalStateException("Packet entity alias already exists: " + alias);
            }
        }
        if (ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("ttl must be > 0 and <= 1h");
        }
        String typeName = name.toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        EntityType type = switch (typeName) {
            case "ARMOR_STAND" -> EntityTypes.ARMOR_STAND;
            case "TEXT_DISPLAY" -> EntityTypes.TEXT_DISPLAY;
            case "ITEM_DISPLAY" -> EntityTypes.ITEM_DISPLAY;
            case "BLOCK_DISPLAY" -> EntityTypes.BLOCK_DISPLAY;
            default -> EntityTypes.getByName(name.toLowerCase(Locale.ROOT).replace('_', '-'));
        };
        if (type == null) {
            type = EntityTypes.getByName(name.toLowerCase(Locale.ROOT).replace('-', '_'));
        }
        if (type == null) throw new IllegalArgumentException("Unknown PacketEvents entity type: " + name);
        if (position == null || position.worldId() == null) {
            throw new IllegalArgumentException("Packet entity requires a valid world and location");
        }
        if (!entitySlots.tryAcquire()) {
            throw new RejectedExecutionException("Packet entity limit (" + MAX_ENTITIES + ") reached");
        }
        // The first entity spawn anchors all subsequent after= offsets in this plan.
        startNanos(context);
        final int entityId = nextEntityId.getAndDecrement();
        boolean registered = false;
        try {
            Set<UUID> viewers = selectViewers(context, position, audience, radius, verticalRadius);
            VirtualEntity entity = new VirtualEntity(entityId, UUID.randomUUID(), type, position, viewers);
            entities.put(entityId, entity);
            registered = true;
            context.scope().set(PREFIX + alias, entity);
            try {
                synchronized (entity) {
                    broadcast(entity, async, context, () -> new WrapperPlayServerSpawnEntity(
                            entity.entityId, entity.uuid, entity.type,
                            new com.github.retrooper.packetevents.protocol.world.Location(
                                    entity.location.x(), entity.location.y(), entity.location.z(),
                                    entity.location.yaw(), entity.location.pitch()),
                            entity.location.yaw(), 0, null));
                }
                entity.expiry = scheduler.schedule(() -> destroy(entity, true, null),
                        ttl.toNanos(), TimeUnit.NANOSECONDS);
            } catch (Throwable throwable) {
                destroy(entity, async, context);
                context.scope().remove(PREFIX + alias);
                throw throwable;
            }
            return entity;
        } catch (RuntimeException | Error error) {
            if (!registered) entitySlots.release();
            throw error;
        }
    }

    public VirtualEntity require(ExecutionContext context, String alias) {
        VirtualEntity entity = context.scope().get(PREFIX + alias, VirtualEntity.class);
        if (entity == null || entity.destroyed.get()) {
            throw new IllegalStateException("Unknown or destroyed packet entity: " + alias);
        }
        return entity;
    }

    public void metadata(ExecutionContext context, VirtualEntity entity, String key,
                         String value, boolean async) {
        synchronized (entity) {
            ensureAlive(entity);
            String normalized = key.toLowerCase(Locale.ROOT).replace('_', '-');
            if (normalized.equals("scale") && entity.type != EntityTypes.TEXT_DISPLAY
                    && entity.type != EntityTypes.ITEM_DISPLAY && entity.type != EntityTypes.BLOCK_DISPLAY) {
                if (!entity.type.isInstanceOf(EntityTypes.LIVINGENTITY)) {
                    throw new IllegalArgumentException("SCALE requires a living entity or display");
                }
                double scale = Double.parseDouble(value);
                if (!Double.isFinite(scale) || scale < 0.0625d || scale > 16d) {
                    throw new IllegalArgumentException("Living entity scale must be within 0.0625..16");
                }
                broadcast(entity, async, context, () -> new WrapperPlayServerUpdateAttributes(
                        entity.entityId,
                        List.of(new WrapperPlayServerUpdateAttributes.Property(
                                Attributes.SCALE, scale, List.of()))));
                return;
            }
            EntityData<?> data = switch (normalized) {
                case "display-name", "custom-name", "name" ->
                        new EntityData<>(2, EntityDataTypes.OPTIONAL_ADV_COMPONENT,
                                value.isEmpty() ? java.util.Optional.empty()
                                        : java.util.Optional.of(legacy(value)));
                case "custom-name-visible", "name-visible" ->
                        new EntityData<>(3, EntityDataTypes.BOOLEAN, Boolean.parseBoolean(value));
                case "silent" -> new EntityData<>(4, EntityDataTypes.BOOLEAN, Boolean.parseBoolean(value));
                case "no-gravity" -> new EntityData<>(5, EntityDataTypes.BOOLEAN, Boolean.parseBoolean(value));
                case "invisible", "glowing" -> {
                    byte flag = normalized.equals("invisible") ? (byte) 0x20 : (byte) 0x40;
                    boolean enabled = Boolean.parseBoolean(value);
                    entity.flags = enabled ? (byte) (entity.flags | flag) : (byte) (entity.flags & ~flag);
                    yield new EntityData<>(0, EntityDataTypes.BYTE, entity.flags);
                }
                case "scale" -> {
                    ensureDisplay(entity);
                    float scale = Float.parseFloat(value);
                    if (!Float.isFinite(scale) || scale < 0f || scale > 100f) {
                        throw new IllegalArgumentException("Display scale must be within 0..100");
                    }
                    yield new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(scale, scale, scale));
                }
                case "text" -> {
                    if (entity.type != EntityTypes.TEXT_DISPLAY) {
                        throw new IllegalArgumentException("'text' requires TEXT_DISPLAY");
                    }
                    yield new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, legacy(value));
                }
                default -> throw new IllegalArgumentException("Unsupported packet metadata: " + key);
            };
            broadcast(entity, async, context,
                    () -> new WrapperPlayServerEntityMetadata(entity.entityId, List.of(data)));
        }
    }

    private Component legacy(String text) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(text);
    }

    private void ensureDisplay(VirtualEntity entity) {
        if (entity.type != EntityTypes.TEXT_DISPLAY && entity.type != EntityTypes.ITEM_DISPLAY
                && entity.type != EntityTypes.BLOCK_DISPLAY) {
            throw new IllegalArgumentException("Metadata scale is supported for DISPLAY entities only; "
                    + "living-entity SCALE requires an attributes packet");
        }
    }

    public void teleport(ExecutionContext context, VirtualEntity entity,
                         LocationSnapshot newLocation, boolean async) {
        synchronized (entity) {
            ensureAlive(entity);
            if (!Objects.equals(entity.location.worldId(), newLocation.worldId())) {
                throw new IllegalArgumentException("Packet entity cannot teleport to another world; destroy and recreate");
            }
            entity.location = newLocation;
            broadcast(entity, async, context, () -> new WrapperPlayServerEntityTeleport(
                    entity.entityId,
                    new Vector3d(newLocation.x(), newLocation.y(), newLocation.z()),
                    newLocation.yaw(), newLocation.pitch(), false));
        }
    }

    public void helmet(ExecutionContext context, VirtualEntity entity,
                       org.bukkit.inventory.ItemStack bukkitItem, boolean async) {
        synchronized (entity) {
            ensureAlive(entity);
            if (entity.type != EntityTypes.ARMOR_STAND) {
                throw new IllegalArgumentException("Skull helmet currently requires ARMOR_STAND");
            }
            // Converting Bukkit ItemStacks must happen on Paper's primary thread.
            com.github.retrooper.packetevents.protocol.item.ItemStack packetItem =
                    context.waitSync(() -> SpigotConversionUtil.fromBukkitItemStack(bukkitItem));
            broadcast(entity, async, context,
                    () -> new WrapperPlayServerEntityEquipment(entity.entityId,
                            List.of(new Equipment(EquipmentSlot.HELMET, packetItem))));
        }
    }

    /** Fast path: packet equipment is prepared and cached before the action starts. */
    public void helmetPacket(ExecutionContext context, VirtualEntity entity,
                             com.github.retrooper.packetevents.protocol.item.ItemStack packetItem,
                             boolean async) {
        synchronized (entity) {
            ensureAlive(entity);
            if (entity.type != EntityTypes.ARMOR_STAND)
                throw new IllegalArgumentException("Skull helmet requires ARMOR_STAND");
            broadcast(entity, async, context,
                    () -> new WrapperPlayServerEntityEquipment(entity.entityId,
                            List.of(new Equipment(EquipmentSlot.HELMET, packetItem))));
        }
    }

    /**
     * Send a visual packet directly through PacketEvents without spawning a Bukkit
     * entity or using Player.spawnParticle/Player.playEffect. Every recipient
     * gets a fresh wrapper because wrappers are mutable serialization buffers.
     * Recipients must already have been selected on the primary thread.
     */
    public void sendVisual(ExecutionContext context, Set<UUID> recipients,
                           boolean async, Supplier<PacketWrapper<?>> factory) {
        Objects.requireNonNull(recipients, "recipients");
        Objects.requireNonNull(factory, "factory");
        if (!active.get() || recipients.isEmpty() || context.cancellation().isCancelled()) return;
        Runnable send = () -> {
            if (!active.get() || context.cancellation().isCancelled()) return;
            for (UUID recipient : recipients) {
                Object channel = PacketEvents.getAPI().getProtocolManager().getChannel(recipient);
                if (channel != null) PacketEvents.getAPI().getProtocolManager().sendPacket(channel, factory.get());
            }
        };
        if (async) send.run();
        else context.sync(send);
    }

    /** Reuse the audience rules for visual-only particle actions. */
    public Set<UUID> viewers(ExecutionContext context, LocationSnapshot location,
                             String audience, double radius, double verticalRadius) {
        return selectViewers(context, location, audience, radius, verticalRadius);
    }

    public boolean isCurrent(ExecutionContext context, String alias, VirtualEntity entity) {
        return !entity.destroyed.get() && context.scope().get(PREFIX + alias, VirtualEntity.class) == entity;
    }

    /** Destroy only the entity captured when the action was scheduled. */
    public void destroyCaptured(ExecutionContext context, String alias,
                                VirtualEntity expected, boolean async) {
        // Don't let a stale timer destroy a new entity that reused the same alias.
        if (context.scope().get(PREFIX + alias, VirtualEntity.class) != expected) return;
        destroy(expected, async, context);
        // No unconditional scope.remove: the alias may have been replaced meanwhile.
        if (context.scope().get(PREFIX + alias, VirtualEntity.class) == expected) {
            context.scope().remove(PREFIX + alias);
        }
    }

    private void destroy(VirtualEntity entity, boolean async, ExecutionContext context) {
        synchronized (entity) {
            if (!entity.destroyed.compareAndSet(false, true)) return;
            if (entity.expiry != null) entity.expiry.cancel(false);
            try {
                broadcast(entity, async, context, () -> new WrapperPlayServerDestroyEntities(entity.entityId));
            } finally {
                entities.remove(entity.entityId, entity);
                entity.viewers.clear();
                entitySlots.release();
            }
        }
    }

    private void broadcast(VirtualEntity entity, boolean async, ExecutionContext context,
                           Supplier<PacketWrapper<?>> packet) {
        Runnable operation = () -> {
            // Construct a fresh PacketWrapper per connection; wrappers are not reusable buffers.
            // ConcurrentHashMap-backed viewer set supports iteration during disconnect
            // without allocating a new immutable set for every metadata packet.
            for (UUID viewer : entity.viewers) {
                Object channel = PacketEvents.getAPI().getProtocolManager().getChannel(viewer);
                if (channel != null) {
                    PacketEvents.getAPI().getProtocolManager().sendPacket(channel, packet.get());
                }
            }
        };
        if (!async && context != null) context.sync(operation);
        else operation.run();
    }

    private void ensureAlive(VirtualEntity entity) {
        if (!active.get() || entity.destroyed.get()) {
            throw new IllegalStateException("Packet entity has been destroyed");
        }
    }

    private Set<UUID> selectViewers(ExecutionContext context, LocationSnapshot position,
                                     String audience, double radius, double verticalRadius) {
        // All Bukkit reads happen on the primary thread regardless of async mode.
        String requested = audience == null ? "actioner" : audience.toLowerCase(Locale.ROOT);
        // During PreparedActionPlan staging, a 100-frame particle sequence
        // must not schedule 100 Bukkit lookups for the same actioner/executor.
        // The cache is scoped to this invocation, never global or cross-world.
        String viewerCacheKey = (requested.equals("actioner") || requested.equals("executor"))
                ? "meteor:packet-viewer:" + requested + ":" + position.worldId() : null;
        if (viewerCacheKey != null) {
            @SuppressWarnings("unchecked")
            Set<UUID> cached = context.scope().get(viewerCacheKey, Set.class);
            if (cached != null) return cached;
        }
        Set<UUID> selected = context.waitSync(() -> {
            String mode = requested;
            double effectiveRadius = radius;
            UUID actioner = context.get(ContextKeys.PLAYER_ID);
            UUID executor = context.get(ContextKeys.EXECUTOR_ID);
            if (executor == null) executor = actioner;
            UUID viewerId = mode.equals("executor") ? executor : actioner;
            World world = Bukkit.getWorld(position.worldId());
            if (world == null) return Set.<UUID>of();
            if (mode.equals("actioner") || mode.equals("executor")) {
                Player player = viewerId == null ? null : Bukkit.getPlayer(viewerId);
                return player != null && player.getWorld().getUID().equals(position.worldId())
                        ? Set.of(player.getUniqueId()) : Set.<UUID>of();
            }
            Set<UUID> result = new HashSet<>();
            String around = "all-players-around-actioner-in-";
            boolean horizontalOnly = mode.startsWith(around + "x-");
            boolean verticalOnly = mode.startsWith(around + "y-");
            boolean threeDimensional = mode.startsWith(around + "x-y-") || mode.equals("nearby");
            if (mode.startsWith(around)) {
                String distance = mode.substring(around.length());
                if (distance.startsWith("x-y-")) distance = distance.substring(4);
                else if (distance.startsWith("x-")) distance = distance.substring(2);
                else if (distance.startsWith("y-")) distance = distance.substring(2);
                effectiveRadius = Double.parseDouble(distance);
            }
            if (!Double.isFinite(effectiveRadius) || effectiveRadius < 0 || !Double.isFinite(verticalRadius) || verticalRadius < 0) {
                throw new IllegalArgumentException("Audience radius must be non-negative and finite");
            }
            if (mode.equals("all-players-in-server")) {
                // A client cannot render entities from a different world; only the
                // matching-world portion of this audience can actually receive it.
                mode = "all-players-in-world";
            }
            if (!mode.equals("all-players-in-world") && !mode.equals("nearby")
                    && !mode.startsWith(around)) {
                throw new IllegalArgumentException("Unknown packet entity audience: " + audience);
            }
            Location center = null;
            if (mode.startsWith(around)) {
                Player origin = actioner == null ? null : Bukkit.getPlayer(actioner);
                if (origin == null || !origin.getWorld().getUID().equals(position.worldId())) {
                    return Set.<UUID>of();
                }
                center = origin.getLocation();
            }
            double centerX = center == null ? position.x() : center.getX();
            double centerY = center == null ? position.y() : center.getY();
            double centerZ = center == null ? position.z() : center.getZ();
            for (Player player : world.getPlayers()) {
                if (!mode.equals("all-players-in-world")) {
                    Location location = player.getLocation();
                    double dx = location.getX() - centerX;
                    double dy = Math.abs(location.getY() - centerY);
                    double dz = location.getZ() - centerZ;
                    double horizontalSq = dx * dx + dz * dz;
                    if (horizontalOnly && horizontalSq > effectiveRadius * effectiveRadius) continue;
                    if (verticalOnly && dy > effectiveRadius) continue;
                    if (threeDimensional && (horizontalSq > effectiveRadius * effectiveRadius || dy > verticalRadius)) continue;
                }
                result.add(player.getUniqueId());
            }
            return result;
        });
        if (viewerCacheKey != null) {
            // Only memoize successful selections; disconnected players should
            // not become visible again until the next invocation.
            if (!selected.isEmpty()) context.scope().set(viewerCacheKey, Set.copyOf(selected));
        }
        return selected;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        removeViewer(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        removeViewer(event.getPlayer().getUniqueId());
    }

    private void removeViewer(UUID viewerId) {
        for (VirtualEntity entity : entities.values()) {
            if (entity.viewers.remove(viewerId) && entity.viewers.isEmpty()) {
                destroy(entity, true, null);
            }
        }
    }

    public int activeEntities() { return entities.size(); }
    public int pendingAnimations() { return pending.get(); }

    public void shutdown() {
        if (!active.compareAndSet(true, false)) return;
        scheduler.shutdownNow();
        for (VirtualEntity entity : List.copyOf(entities.values())) {
            destroy(entity, true, null);
        }
        textures.clear();
        if (listenerRegistered.get()) org.bukkit.event.HandlerList.unregisterAll(this);
    }

    public static final class VirtualEntity {
        private final int entityId;
        private final UUID uuid;
        private final EntityType type;
        private volatile LocationSnapshot location;
        private final Set<UUID> viewers;
        private final AtomicBoolean destroyed = new AtomicBoolean();
        private volatile ScheduledFuture<?> expiry;
        private byte flags;

        private VirtualEntity(int entityId, UUID uuid, EntityType type,
                              LocationSnapshot location, Set<UUID> viewers) {
            this.entityId = entityId;
            this.uuid = uuid;
            this.type = type;
            this.location = location;
            this.viewers = ConcurrentHashMap.newKeySet();
            this.viewers.addAll(viewers);
        }
        public int entityId() { return entityId; }
        public UUID uuid() { return uuid; }
        public LocationSnapshot location() { return location; }
    }
}
