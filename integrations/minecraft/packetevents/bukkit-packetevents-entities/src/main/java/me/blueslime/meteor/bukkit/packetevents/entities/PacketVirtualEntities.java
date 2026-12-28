package me.blueslime.meteor.bukkit.packetevents.entities;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import java.time.Instant;
import java.util.function.Consumer;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.entity.data.*;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemProfile;
import me.blueslime.meteor.minecraft.skins.api.SkinTexture;
import me.blueslime.meteor.minecraft.skins.codec.SkinPropertyCodec;
import java.nio.charset.StandardCharsets;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import me.blueslime.meteor.bukkit.packetevents.core.PacketEventsBridge;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.virtualentities.api.*;
import me.blueslime.meteor.text.api.Text;
import me.blueslime.meteor.text.adventure.AdventureText;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded viewer-local fake IDs, immutable entity snapshots and independently expiring lifetimes.
 * Never acquires native Bukkit entities and never reuses mutable packet wrappers.
 */
public final class PacketVirtualEntities
    implements VirtualEntityTransport, VirtualInteractionSource, Listener {
    private static final AdventureText ADVENTURE = new AdventureText();
    private static final AtomicInteger NEXT_ID = new AtomicInteger(-1_000_000);

    private record Key(
        UUID viewer,
        UUID logical
    ) {}

    private static final class State {
        final int id;
        final Object channel;
        final UUID session;
        final ViewerBinding binding;
        VirtualEntity entity;
        TimerHandle expiry;
        long lastInteraction;

        State(int id, Object channel, UUID session, VirtualEntity entity) {
            this.id = id;
            this.channel = channel;
            this.session = session;
            this.binding = new ViewerBinding(session, channel);
            this.entity = entity;
        }
    }

    private final PlayerDirectory directory;
    private final TimerScope timers;
    private final int maximum, perViewer;
    private final Map<Key, State> entities = new HashMap<>();
    private final Map<Integer, Key> wireIds = new HashMap<>();
    private final Map<UUID, Set<Key>> viewers = new HashMap<>(), logicalEntities = new HashMap<>();
    private boolean closed;
    private final AutoCloseable observer;
    private final PacketInteractionDispatch interactions;

    public PacketVirtualEntities(
        PlayerDirectory directory,
        TimerScheduler scheduler,
        NamespacedKey owner,
        int maximum,
        int perViewer
    ) {
        this(directory, scheduler, owner, maximum, perViewer, null, e -> {});
    }

    public PacketVirtualEntities(
        PlayerDirectory directory,
        TimerScheduler scheduler,
        NamespacedKey owner,
        int maximum,
        int perViewer,
        TaskExecutor callbacks,
        Consumer<Throwable> errors
    ) {
        if (maximum < 1 || perViewer < 1 || perViewer > maximum || maximum > 100_000) {
            throw new IllegalArgumentException("Invalid entity limits");
        }
        if (PacketEventsBridge.require()
            .getServerManager()
            .getVersion()
            .isOlderThan(ServerVersion.V_1_21_11)) {
            throw new UnsupportedOperationException("Packet visuals require server 1.21.11+");
        }
        this.directory = Objects.requireNonNull(directory);
        this.maximum = maximum;
        this.perViewer = perViewer;
        timers = scheduler.openScope(owner);
        try {
            interactions = callbacks == null
                ? null
                : new PacketInteractionDispatch(
                    callbacks,
                    owner.child("interaction"),
                    Math.min(maximum, 256),
                    errors
                );
        } catch (RuntimeException ex) {
            timers.close();
            throw ex;
        }
        try {
            observer = PacketEventsBridge.listen(
                new PacketListenerAbstract() {
                    @Override
                    public void onUserDisconnect(UserDisconnectEvent event) {
                        disconnect(
                            event.getUser().getUUID(),
                            event.getUser().getChannel()
                        );
                    }

                    @Override
                    public void onPacketReceive(PacketReceiveEvent event) {
                        if (event.getPacketType() == PacketType.Play.Client.INTERACT_ENTITY) {
                            try {
                                receive(event);
                            } catch (RuntimeException malformed) {
                                /* malformed or retired client packet */
                            }
                        }
                    }
                }
            );
        } catch (RuntimeException ex) {
            timers.close();
            if (interactions != null) {
                interactions.close();
            }
            throw ex;
        }
    }

    @Override
    public AutoCloseable subscribe(Consumer<VirtualInteraction> listener) {
        if (interactions == null) {
            throw new UnsupportedOperationException(
                "Interaction callbacks require an owned worker scope"
            );
        }
        return interactions.subscribe(listener);
    }

    private synchronized void receive(PacketReceiveEvent event) {
        var packet = new WrapperPlayClientInteractEntity(event);
        var key = wireIds.get(packet.getEntityId());
        if (key == null || closed || !key.viewer().equals(event.getUser().getUUID())) {
            return;
        }
        var state = entities.get(key);
        if (state == null
            || state.channel != event.getUser().getChannel()
            || !live(key.viewer(), state)) {
            return;
        }
        event.setCancelled(
            true
        ); // Never forward a client click on our fake entity to the real server.
        if (interactions == null || state.entity.kind() != VirtualEntity.Kind.INTERACTION) {
            return;
        }
        var snap = snapshot(key.viewer());
        if (!PacketInteractionDispatch.nearby(snap, state.entity, Instant.now())) {
            return;
        }
        long now = System.nanoTime();
        if (state.lastInteraction != 0 && now - state.lastInteraction < 50_000_000L) {
            return;
        }
        state.lastInteraction = now;
        try {
            var kind = VirtualInteraction.Kind.valueOf(packet.getAction().name());
            var hand = kind == VirtualInteraction.Kind.ATTACK
                ? Optional.<VirtualInteraction.Hand>empty()
                : Optional.of(
                    packet.getHand().name().equals("OFF_HAND")
                        ? VirtualInteraction.Hand.OFF
                        : VirtualInteraction.Hand.MAIN
                );
            var hit = kind == VirtualInteraction.Kind.INTERACT_AT
                ? Optional.of(
                    new VirtualInteraction.Hit(
                        packet.getTarget().orElseThrow().getX(),
                        packet.getTarget().orElseThrow().getY(),
                        packet.getTarget().orElseThrow().getZ()
                    )
                )
                : Optional.<VirtualInteraction.Hit>empty();
            var intent = new VirtualInteraction(
                key.viewer(),
                state.session,
                key.logical(),
                kind,
                hand,
                hit
            );
            interactions.publish(intent, () -> interactionLive(key, state));
        } catch (RuntimeException malformed) {
            /* invalid network data is not an authorized callback */
        }
    }

    private synchronized boolean interactionLive(Key key, State state) {
        return !closed
            && entities.get(key) == state
            && live(key.viewer(), state)
            && PacketInteractionDispatch.nearby(
                snapshot(key.viewer()),
                state.entity,
                Instant.now()
            );
    }

    private PlayerSnapshot snapshot(UUID viewer) {
        return directory
            .find(new PlayerId(viewer))
            .orElseThrow(() -> new CancellationException("Viewer offline"));
    }

    private Object channel(UUID viewer) {
        var protocol = PacketEventsBridge.require().getProtocolManager();
        Object channel = protocol.getChannel(viewer);
        if (channel == null) {
            throw new CancellationException("Viewer disconnected");
        }
        if (protocol.getClientVersion(channel).isOlderThan(ClientVersion.V_1_21_11)) {
            throw new UnsupportedOperationException("Packet visuals require client 1.21.11+");
        }
        return channel;
    }

    public synchronized void sendVisual(
        UUID viewer,
        UUID expectedSession,
        WorldId world,
        PacketWrapper<?> packet
    ) {
        if (closed) {
            throw new IllegalStateException("Entity transport closed");
        }
        var before = snapshot(viewer);
        if (!expectedSession.equals(before.session())
            || before.location().filter(l -> l.world().equals(world)).isEmpty()) {
            throw new CancellationException("Viewer session or world changed");
        }
        Object connection = channel(viewer);
        var after = snapshot(viewer);
        if (!expectedSession.equals(after.session())
            || after.location().filter(l -> l.world().equals(world)).isEmpty()) {
            throw new CancellationException("Viewer session or world changed");
        }
        send(connection, packet);
    }

    private void send(Object channel, PacketWrapper<?> packet) {
        PacketEventsBridge.require().getProtocolManager().sendPacket(channel, packet);
    }

    private static int id() {
        return NEXT_ID.getAndUpdate(
            x -> {
                if (x == Integer.MIN_VALUE) {
                    throw new RejectedExecutionException("Packet ID exhausted");
                }
                return x - 1;
            }
        );
    }

    private void validateWorld(PlayerSnapshot snapshot, VirtualEntity entity) {
        if (snapshot.location()
            .filter(l -> l.world().equals(entity.location().world()))
            .isEmpty()) {
            throw new IllegalArgumentException("Entity is outside viewer's world snapshot");
        }
    }

    @Override
    public CompletionStage<Void> spawn(UUID viewer, VirtualEntity entity) {
        return spawn(viewer, entity, Duration.ofSeconds(30));
    }

    public CompletionStage<Void> spawn(UUID viewer, VirtualEntity entity, Duration ttl) {
        return spawn(viewer, null, entity, ttl);
    }

    public synchronized CompletionStage<Void> spawn(
        UUID viewer,
        UUID expectedSession,
        VirtualEntity entity,
        Duration ttl
    ) {
        try {
            if (closed) {
                throw new IllegalStateException("Entity transport closed");
            }
            if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(Duration.ofMinutes(10)) > 0) {
                throw new IllegalArgumentException("TTL outside limits");
            }
            var key = new Key(viewer, entity.id());
            var snap = snapshot(viewer);
            if (expectedSession != null && !expectedSession.equals(snap.session())) {
                throw new CancellationException("Viewer session changed");
            }
            var ch = channel(viewer);
            if (!snapshot(viewer).session().equals(snap.session())) {
                throw new CancellationException("Viewer session changed");
            }
            validateWorld(snap, entity);
            // Reconnection invalidates the prior generation. Do not send cleanup into the new
            // connection.
            discardStale(viewer, snap.session(), ch);
            if (entities.containsKey(key)) {
                throw new IllegalStateException("Entity ID already active");
            }
            if (entities.size() >= maximum
                || viewers.getOrDefault(viewer, Set.of()).size() >= perViewer) {
                throw new RejectedExecutionException("Virtual entity capacity");
            }
            var state = new State(id(), ch, snap.session(), entity);
            entities.put(key, state);
            wireIds.put(state.id, key);
            viewers.computeIfAbsent(viewer, k -> new HashSet<>()).add(key);
            logicalEntities.computeIfAbsent(entity.id(), k -> new HashSet<>()).add(key);
            var l = entity.location();
            var type = switch (entity.kind()) {
            case ARMOR_STAND -> EntityTypes.ARMOR_STAND;
            case TEXT_DISPLAY -> EntityTypes.TEXT_DISPLAY;
            case INTERACTION -> EntityTypes.INTERACTION;
            case ITEM_DISPLAY -> EntityTypes.ITEM_DISPLAY;
            case BLOCK_DISPLAY -> EntityTypes.BLOCK_DISPLAY;
            };
            try {
                send(
                    ch,
                    new WrapperPlayServerSpawnEntity(
                        state.id,
                        entity.id(),
                        type,
                        new Location(l.x(), l.y(), l.z(), l.yaw(), l.pitch()),
                        l.yaw(),
                        0,
                        null
                    )
                );
                send(ch, metadata(state));
                sendAppearance(state, null);
                state.expiry = timers.schedule(
                    ttl,
                    () -> {
                        synchronized (this) {
                            if (entities.get(key) == state) {
                                retire(key, state, true);
                            }
                        }
                    }
                );
            } catch (RuntimeException e) {
                retire(key, state, true);
                throw e;
            }
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private WrapperPlayServerEntityMetadata metadata(State state) {
        var e = state.entity;
        byte flags = (byte) ((e.invisible() ? 0x20 : 0) | (e.glowing() ? 0x40 : 0));
        var list = new ArrayList<EntityData<?>>();
        list.add(new EntityData<>(0, EntityDataTypes.BYTE, flags));
        list.add(
            new EntityData<>(
                2,
                EntityDataTypes.OPTIONAL_ADV_COMPONENT,
                e.kind() == VirtualEntity.Kind.TEXT_DISPLAY
                    ? Optional.empty()
                    : e.name().map(ADVENTURE::render)
            )
        );
        list.add(new EntityData<>(3, EntityDataTypes.BOOLEAN, e.nameVisible()));
        list.add(new EntityData<>(4, EntityDataTypes.BOOLEAN, e.appearance().silent()));
        list.add(new EntityData<>(5, EntityDataTypes.BOOLEAN, e.appearance().noGravity()));
        if (e.kind() == VirtualEntity.Kind.TEXT_DISPLAY
            || e.kind() == VirtualEntity.Kind.ITEM_DISPLAY
            || e.kind() == VirtualEntity.Kind.BLOCK_DISPLAY) {
            float scale = (float) e.appearance().scale();
            var transform = e.appearance()
                .transform()
                .orElseGet(
                    () -> new VirtualEntity.Transform(
                        new VirtualEntity.Vec(0, 0, 0),
                        new VirtualEntity.Vec(scale, scale, scale),
                        VirtualEntity.Rotation.identity(),
                        VirtualEntity.Rotation.identity(),
                        0,
                        0,
                        0
                    )
                );
            list.add(new EntityData<>(8, EntityDataTypes.INT, transform.delay()));
            list.add(new EntityData<>(9, EntityDataTypes.INT, transform.duration()));
            list.add(new EntityData<>(10, EntityDataTypes.INT, transform.teleportDuration()));
            list.add(
                new EntityData<>(
                    11,
                    EntityDataTypes.VECTOR3F,
                    vector(transform.translation())
                )
            );
            list.add(new EntityData<>(12, EntityDataTypes.VECTOR3F, vector(transform.scale())));
            list.add(
                new EntityData<>(13, EntityDataTypes.QUATERNION, quaternion(transform.left()))
            );
            list.add(
                new EntityData<>(
                    14,
                    EntityDataTypes.QUATERNION,
                    quaternion(transform.right())
                )
            );
        }
        if (e.kind() == VirtualEntity.Kind.INTERACTION) {
            var hit = e.appearance().hitbox();
            list.add(new EntityData<>(8, EntityDataTypes.FLOAT, hit.width()));
            list.add(new EntityData<>(9, EntityDataTypes.FLOAT, hit.height()));
            list.add(new EntityData<>(10, EntityDataTypes.BOOLEAN, hit.response()));
        }
        if (e.kind() == VirtualEntity.Kind.ITEM_DISPLAY) {
            list.add(
                new EntityData<>(
                    23,
                    EntityDataTypes.ITEMSTACK,
                    item(e.appearance().item().orElseThrow(), e.appearance().skin())
                )
            );
        }
        if (e.kind() == VirtualEntity.Kind.BLOCK_DISPLAY) {
            list.add(
                new EntityData<>(
                    23,
                    EntityDataTypes.BLOCK_STATE,
                    WrappedBlockState.getByString(
                        ClientVersion.V_1_21_11,
                        e.appearance().block().orElseThrow().toString()
                    )
                        .getGlobalId()
                )
            );
        }
        if (e.kind() == VirtualEntity.Kind.TEXT_DISPLAY) {
            list.add(
                new EntityData<>(
                    23,
                    EntityDataTypes.ADV_COMPONENT,
                    ADVENTURE.render(e.name().orElseThrow())
                )
            );
        }
        return new WrapperPlayServerEntityMetadata(state.id, list);
    }

    private static Vector3f vector(VirtualEntity.Vec v) {
        return new Vector3f(v.x(), v.y(), v.z());
    }

    private static Quaternion4f quaternion(VirtualEntity.Rotation v) {
        return new Quaternion4f(v.x(), v.y(), v.z(), v.w());
    }

    private static ItemStack item(NamespacedKey material, Optional<SkinTexture> skin) {
        var type = Objects.requireNonNull(
            ItemTypes.getByName(material.toString()),
            "Unknown packet item"
        );
        var builder = ItemStack.builder().type(type).amount(1);
        skin.ifPresent(texture -> builder.component(ComponentTypes.PROFILE, profile(texture)));
        return builder.build();
    }

    static ItemProfile profile(SkinTexture texture) {
        var property = texture.property()
            .map(
                p -> {
                    if (!SkinPropertyCodec.decode(p).url().equals(texture.url())) {
                        throw new IllegalArgumentException(
                            "Skin property URL mismatch"
                        );
                    }
                    return p;
                }
            )
            .orElseGet(
                () -> new SkinTexture.Property(
                    Base64.getEncoder()
                        .encodeToString(
                            ("{\"textures\":{\"SKIN\":{\"url\":\""
                                + texture.url()
                                + "\"}}}")
                                .getBytes(
                                    StandardCharsets.UTF_8
                                )
                        ),
                    Optional.empty()
                )
            );
        var id = UUID.nameUUIDFromBytes(texture.url().toString().getBytes(StandardCharsets.UTF_8));
        return new ItemProfile(
            null,
            id,
            List.of(
                new ItemProfile.Property(
                    "textures",
                    property.value(),
                    property.signature().orElse(null)
                )
            )
        );
    }

    private void sendAppearance(State state, VirtualEntity previous) {
        var e = state.entity;
        if (e.kind() != VirtualEntity.Kind.ARMOR_STAND) {
            return;
        }
        var a = e.appearance();
        if (previous == null || previous.appearance().scale() != a.scale()) {
            send(
                state.channel,
                new WrapperPlayServerUpdateAttributes(
                    state.id,
                    List.of(
                        new WrapperPlayServerUpdateAttributes.Property(
                            Attributes.SCALE,
                            a.scale(),
                            List.of()
                        )
                    )
                )
            );
        }
        var changes = new ArrayList<Equipment>();
        if (previous == null && a.helmet().isPresent()
            || previous != null
                && (!previous.appearance().helmet().equals(a.helmet())
                    || !previous.appearance().skin().equals(a.skin()))) {
            changes.add(
                new Equipment(
                    EquipmentSlot.HELMET,
                    a.helmet()
                        .map(material -> item(material, a.skin()))
                        .orElse(ItemStack.EMPTY)
                )
            );
        }
        for (var slot : VirtualEntity.Equipment.values()) {
            var material = a.equipment().get(slot);
            var old = previous == null ? null : previous.appearance().equipment().get(slot);
            if (!Objects.equals(material, old)) {
                changes.add(
                    new Equipment(
                        EquipmentSlot.valueOf(slot.name()),
                        material == null
                            ? ItemStack.EMPTY
                            : item(material, Optional.empty())
                    )
                );
            }
        }
        if (!changes.isEmpty()) {
            send(state.channel, new WrapperPlayServerEntityEquipment(state.id, changes));
        }
    }

    public synchronized List<UUID> viewers(UUID logical) {
        return logicalEntities.getOrDefault(logical, Set.of()).stream()
            .filter(key -> live(key.viewer(), entities.get(key)))
            .map(Key::viewer)
            .sorted()
            .toList();
    }

    public synchronized Optional<VirtualEntity> current(UUID viewer, UUID entity) {
        var state = entities.get(new Key(viewer, entity));
        return state != null && live(viewer, state) ? Optional.of(state.entity) : Optional.empty();
    }

    @Override
    public synchronized CompletionStage<Void> update(UUID viewer, VirtualEntity entity) {
        try {
            if (closed) {
                throw new IllegalStateException("Closed");
            }
            var state = entities.get(new Key(viewer, entity.id()));
            if (state == null || !live(viewer, state)) {
                throw new CancellationException("Entity retired");
            }
            if (state.entity.kind() != entity.kind()
                || !state.entity.location().world().equals(entity.location().world())) {
                throw new IllegalArgumentException(
                    "Entity world or type change requires destroy/spawn"
                );
            }
            validateWorld(snapshot(viewer), entity);
            var old = state.entity;
            state.entity = entity;
            var l = entity.location();
            try {
                if (!old.location().equals(l)) {
                    send(
                        state.channel,
                        new WrapperPlayServerEntityTeleport(
                            state.id,
                            new Vector3d(l.x(), l.y(), l.z()),
                            l.yaw(),
                            l.pitch(),
                            false
                        )
                    );
                }
                if (!old.equals(entity)) {
                    send(state.channel, metadata(state));
                    sendAppearance(state, old);
                }
            } catch (RuntimeException e) {
                retire(new Key(viewer, entity.id()), state, true);
                throw e;
            }
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private boolean live(UUID viewer, State state) {
        try {
            return state.binding.matches(
                snapshot(viewer).session(),
                PacketEventsBridge.require().getProtocolManager().getChannel(viewer)
            );
        } catch (RuntimeException e) {
            return false;
        }
    }

    private List<Key> viewerKeys(UUID viewer) {
        return List.copyOf(viewers.getOrDefault(viewer, Set.of()));
    }

    private void discardStale(UUID viewer, UUID session, Object channel) {
        for (var key : viewerKeys(viewer)) {
            var state = entities.get(key);
            if (!state.binding.matches(session, channel)) {
                retire(key, state, false);
            }
        }
    }

    private void retire(Key key, State state, boolean send) {
        if (!entities.remove(key, state)) {
            return;
        }
        wireIds.remove(state.id, key);
        var keys = viewers.get(key.viewer());
        keys.remove(key);
        if (keys.isEmpty()) {
            viewers.remove(key.viewer());
        }
        var logical = logicalEntities.get(key.logical());
        logical.remove(key);
        if (logical.isEmpty()) {
            logicalEntities.remove(key.logical());
        }
        if (state.expiry != null) {
            state.expiry.cancel();
        }
        if (send && live(key.viewer(), state)) {
            send(state.channel, new WrapperPlayServerDestroyEntities(state.id));
        }
    }

    @Override
    public synchronized CompletionStage<Void> destroy(UUID viewer, UUID entity) {
        try {
            var key = new Key(viewer, entity);
            var state = entities.get(key);
            if (state != null) {
                retire(key, state, true);
            }
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public synchronized CompletionStage<Void> clear(UUID viewer) {
        try {
            for (var key : viewerKeys(viewer)) {
                retire(key, entities.get(key), true);
            }
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private synchronized void disconnect(UUID viewer, Object channel) {
        for (var key : viewerKeys(viewer)) {
            var state = entities.get(key);
            if (state.channel == channel) {
                retire(key, state, false);
            }
        }
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        Object channel = PacketEventsBridge.require().getPlayerManager().getChannel(e.getPlayer());
        disconnect(e.getPlayer().getUniqueId(), channel);
    }

    @EventHandler
    public synchronized void world(PlayerChangedWorldEvent e) {
        UUID viewer = e.getPlayer().getUniqueId();
        Object channel = PacketEventsBridge.require().getPlayerManager().getChannel(e.getPlayer());
        for (var key : viewerKeys(viewer)) {
            var state = entities.get(key);
            if (state.channel == channel) {
                retire(key, state, true);
            }
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            for (var e : List.copyOf(entities.entrySet())) {
                try {
                    retire(e.getKey(), e.getValue(), true);
                } catch (RuntimeException ignored) {}
            }
        }
        timers.close();
        HandlerList.unregisterAll(this);
        try {
            observer.close();
        } catch (Exception e) {
            throw new IllegalStateException("Packet entity observer cleanup failed", e);
        } finally {
            if (interactions != null) {
                interactions.close();
            }
        }
    }
}
