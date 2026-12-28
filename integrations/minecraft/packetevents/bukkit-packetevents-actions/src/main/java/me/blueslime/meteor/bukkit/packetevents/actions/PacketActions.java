package me.blueslime.meteor.bukkit.packetevents.actions;

import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.data.ParticleDustData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEffect;
import com.github.retrooper.packetevents.protocol.particle.type.*;
import com.github.retrooper.packetevents.util.*;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.actions.compiler.*;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.bukkit.packetevents.core.PacketEventsBridge;
import me.blueslime.meteor.bukkit.packetevents.entities.PacketVirtualEntities;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.expressions.api.Expression.Type;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.skins.api.*;
import me.blueslime.meteor.minecraft.skins.codec.SkinPropertyCodec;
import java.net.URI;
import java.time.Instant;
import java.time.Duration;
import me.blueslime.meteor.minecraft.virtualentities.api.VirtualEntity;
import me.blueslime.meteor.text.api.Text;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/**
 * Compiled viewer-local packet effects. Eager absolute actions resolve detached parameters once.
 * Alias IDs are invocation-private, so delayed destruction cannot affect another action plan.
 */
public final class PacketActions {
    record Viewer(
        UUID id,
        UUID session
    ) {}

    interface VisualPort {
        default List<Viewer> audience(
            ActionContext context,
            MinecraftLocation location,
            String mode,
            double radius,
            double vertical
        ) {
            if (!mode.equals("self")) {
                throw new UnsupportedOperationException("Detached directory unavailable");
            }
            return List.of(new Viewer(context.requirePlayer(), session(context)));
        }

        default List<UUID> viewers(ActionContext context, UUID logical) {
            return List.of(context.requirePlayer());
        }

        void check(ActionContext context);

        CompletionStage<Void> spawn(
            UUID viewer,
            UUID session,
            VirtualEntity entity,
            java.time.Duration ttl
        );

        Optional<VirtualEntity> current(UUID viewer, UUID entity);

        CompletionStage<Void> update(UUID viewer, VirtualEntity entity);

        CompletionStage<Void> destroy(UUID viewer, UUID entity);

        void particle(UUID viewer, UUID session, WorldId world, WrapperPlayServerParticle packet);

        default void effect(
            UUID viewer,
            UUID session,
            WorldId world,
            WrapperPlayServerEffect packet
        ) {
            throw new UnsupportedOperationException("World effects unavailable");
        }
    }

    private final VisualPort port;
    private final Optional<SkinService> skins;

    PacketActions(VisualPort port) {
        this.port = Objects.requireNonNull(port);
        this.skins = Optional.empty();
    }

    public PacketActions(BukkitExecution execution, PacketVirtualEntities entities) {
        this(execution, entities, null);
    }

    public PacketActions(
        BukkitExecution execution,
        PacketVirtualEntities entities,
        PlayerDirectory directory
    ) {
        this(execution, entities, directory, Optional.empty());
    }

    public PacketActions(
        BukkitExecution execution,
        PacketVirtualEntities entities,
        PlayerDirectory directory,
        Optional<SkinService> skins
    ) {
        this.skins = Objects.requireNonNull(skins);
        Objects.requireNonNull(execution);
        Objects.requireNonNull(entities);
        this.port = new VisualPort() {
            public void check(ActionContext context) {
                execution.check(context);
            }

            public List<Viewer> audience(
                ActionContext context,
                MinecraftLocation location,
                String mode,
                double radius,
                double vertical
            ) {
                if (mode.equals("self")) {
                    return VisualPort.super.audience(
                        context,
                        location,
                        mode,
                        radius,
                        vertical
                    );
                }
                if (mode.equals("executor")) {
                    if (directory == null) {
                        throw new UnsupportedOperationException(
                            "Player directory unavailable"
                        );
                    }
                    UUID id = UUID.fromString(
                        context.attributes()
                            .getOrDefault(
                                "executor",
                                context.requirePlayer().toString()
                            )
                    );
                    return directory
                        .find(new PlayerId(id))
                        .filter(
                            p -> p.location()
                                .filter(
                                    l -> l.world()
                                        .equals(
                                            location
                                                .world()
                                        )
                                )
                                .isPresent()
                        )
                        .map(p -> List.of(new Viewer(id, p.session())))
                        .orElse(List.of());
                }
                if (directory == null) {
                    throw new UnsupportedOperationException("Player directory unavailable");
                }
                return selectAudience(
                    directory.snapshot(),
                    location,
                    mode,
                    radius,
                    vertical,
                    Instant.now()
                );
            }

            public List<UUID> viewers(ActionContext context, UUID logical) {
                return entities.viewers(logical);
            }

            public CompletionStage<Void> spawn(
                UUID viewer,
                UUID session,
                VirtualEntity e,
                java.time.Duration ttl
            ) {
                return entities.spawn(viewer, session, e, ttl);
            }

            public Optional<VirtualEntity> current(UUID viewer, UUID entity) {
                return entities.current(viewer, entity);
            }

            public CompletionStage<Void> update(UUID viewer, VirtualEntity e) {
                return entities.update(viewer, e);
            }

            public CompletionStage<Void> destroy(UUID viewer, UUID entity) {
                return entities.destroy(viewer, entity);
            }

            public void particle(
                UUID viewer,
                UUID session,
                WorldId world,
                WrapperPlayServerParticle packet
            ) {
                entities.sendVisual(viewer, session, world, packet);
            }

            public void effect(
                UUID viewer,
                UUID session,
                WorldId world,
                WrapperPlayServerEffect packet
            ) {
                entities.sendVisual(viewer, session, world, packet);
            }
        };
    }

    static List<Viewer> selectAudience(
        PlayerDirectory.View view,
        MinecraftLocation center,
        String mode,
        double radius,
        double vertical,
        Instant now
    ) {
        if (!Set.of("world", "nearby", "horizontal", "vertical").contains(mode)) {
            throw new IllegalArgumentException("Unknown audience " + mode);
        }
        if (!Double.isFinite(radius)
            || !Double.isFinite(vertical)
            || radius < 0
            || radius > 256
            || vertical < 0
            || vertical > 256) {
            throw new IllegalArgumentException("Audience radius outside limits");
        }
        var result = view.players().values().stream()
            .filter(
                p -> p.location()
                    .filter(
                        l -> l.world().equals(center.world())
                            && (mode.equals("world")
                                || (!p.observedAt()
                                    .isBefore(
                                        now
                                            .minusSeconds(
                                                2
                                            )
                                    )
                                    && (mode
                                        .equals(
                                            "horizontal"
                                        )
                                        || Math
                                            .abs(
                                                l
                                                    .y()
                                                    - center
                                                        .y()
                                            ) <= vertical)
                                    && (mode
                                        .equals(
                                            "vertical"
                                        )
                                        || Math
                                            .hypot(
                                                l
                                                    .x()
                                                    - center
                                                        .x(),
                                                l
                                                    .z()
                                                    - center
                                                        .z()
                                            ) <= radius)))
                    )
                    .isPresent()
            )
            .map(p -> new Viewer(p.id().value(), p.session()))
            .sorted(Comparator.comparing(Viewer::id))
            .limit(257)
            .toList();
        if (result.size() > 256) {
            throw new RejectedExecutionException("Packet audience capacity");
        }
        return result;
    }

    private Function<ActionContext, List<Viewer>> audience(
        ActionNode n,
        ActionCompiler.Compilation c,
        Function<ActionContext, MinecraftLocation> location
    ) {
        var audience = c.text(n.get("audience", n.get("for", "self")));
        var radius = numeric(c, n.get("radius", "32"));
        var vertical = numeric(c, n.get("vertical", n.get("vertical-radius", "32")));
        return ctx -> {
            String mode = audience.apply(ctx).plain().toLowerCase(Locale.ROOT);
            double r = radius.apply(ctx), v = vertical.apply(ctx);
            var center = location.apply(ctx);
            if (mode.equals("actioner")) {
                mode = "self";
            }
            if (Set.of("all-players-in-world", "all-players-in-server").contains(mode)) {
                mode = "world";
            }
            String around = "all-players-around-actioner-in-";
            if (mode.startsWith(around)) {
                var distance = mode.substring(around.length());
                mode = "nearby";
                if (distance.startsWith("x-y-")) {
                    distance = distance.substring(4);
                } else if (distance.startsWith("x-")) {
                    mode = "horizontal";
                    distance = distance.substring(2);
                } else if (distance.startsWith("y-")) {
                    mode = "vertical";
                    distance = distance.substring(2);
                }
                r = Double.parseDouble(distance);
                v = r;
                center = base(ctx);
            }
            if (!Set.of("self", "executor", "world", "nearby", "horizontal", "vertical")
                .contains(mode)) {
                throw new IllegalArgumentException("Unknown audience " + mode);
            }
            return port.audience(ctx, center, mode, r, v);
        };
    }

    private static void only(ActionNode n, String... args) {
        var keys = new HashSet<>(PacketLocations.KEYS);
        keys.addAll(List.of(args));
        keys.addAll(Set.of("async"));
        if (n.attributes().containsKey("async")) {
            bool(n.get("async", "true"));
        }
        n.only(keys.toArray(String[]::new));
    }

    private static CompletionStage<Void> all(List<CompletionStage<Void>> stages) {
        return CompletableFuture.allOf(
            stages.stream()
                .map(CompletionStage::toCompletableFuture)
                .toArray(CompletableFuture[]::new)
        );
    }

    private static UUID session(ActionContext context) {
        return UUID.fromString(
            Objects.requireNonNull(
                context.attributes().get(BukkitExecution.SESSION),
                "Missing viewer session"
            )
        );
    }

    private static String claim(String alias) {
        return "packet:" + alias;
    }

    private static UUID id(ActionContext ctx, String alias) {
        return ctx.claimed(claim(alias))
            .orElseThrow(() -> new IllegalStateException("Unknown packet alias " + alias));
    }

    public static Optional<UUID> logicalId(ActionContext ctx, String alias) {
        return ctx.claimed(claim(alias));
    }

    private static Function<ActionContext, String> alias(
        ActionNode node,
        ActionCompiler.Compilation c
    ) {
        var text = c.text(node.get("id", node.get("with-id", node.payload())));
        return ctx -> {
            String a = text.apply(ctx).plain().strip();
            if (!a.matches("[a-zA-Z0-9_-]{1,64}")) {
                throw new IllegalArgumentException("Invalid packet alias");
            }
            return a;
        };
    }

    private static Optional<NamespacedKey> content(String s) {
        return s.isBlank()
            ? Optional.empty()
            : Optional.of(
                NamespacedKey.parse(
                    s.contains(":")
                        ? s.toLowerCase(Locale.ROOT)
                        : "minecraft:" + s.toLowerCase(Locale.ROOT)
                )
            );
    }

    private static final NamespacedKey HEAD = NamespacedKey.parse("minecraft:player_head");

    static Optional<SkinTexture> texture(String source, Optional<SkinService> skins) {
        var value = source.strip();
        if (value.isEmpty()) {
            return Optional.empty();
        }
        if (value.startsWith("hash:")) {
            return Optional.of(SkinTexture.ofHash(value.substring(5)));
        }
        if (value.matches("[a-fA-F0-9]{32,128}")) {
            return Optional.of(SkinTexture.ofHash(value));
        }
        if (value.startsWith("https://") || value.startsWith("http://")) {
            return Optional.of(new SkinTexture(URI.create(value), Optional.empty()));
        }
        if (value.startsWith("base64:")) {
            return Optional.of(
                SkinPropertyCodec.decode(
                    new SkinTexture.Property(value.substring(7), Optional.empty())
                )
            );
        }
        SkinRequest request = value.startsWith("uuid:")
            ? new SkinRequest.PlayerId(UUID.fromString(value.substring(5)))
            : new SkinRequest.PlayerName(
                value.startsWith("player:") ? value.substring(7) : value
            );
        return Optional.of(
            skins.orElseThrow(() -> new IllegalStateException("Skin provider unavailable"))
                .cached(request)
                .orElseThrow(
                    () -> new IllegalStateException(
                        "Skin not in cache; resolve before action execution"
                    )
                )
        );
    }

    private static double bound(double value, double max) {
        if (!Double.isFinite(value) || Math.abs(value) > max) {
            throw new IllegalArgumentException("Invalid coordinate or offset");
        }
        return value;
    }

    private static Function<ActionContext, Double> numeric(
        ActionCompiler.Compilation c,
        String source
    ) {
        var value = c.value(source, Type.NUMBER);
        return ctx -> value.apply(ctx).number().doubleValue();
    }

    private static MinecraftLocation base(ActionContext c) {
        var a = c.attributes();
        return new MinecraftLocation(
            new WorldId(
                NamespacedKey.parse(
                    Objects.requireNonNull(a.get("world"), "Missing captured world")
                )
            ),
            Double.parseDouble(a.get("x")),
            Double.parseDouble(a.get("y")),
            Double.parseDouble(a.get("z")),
            Float.parseFloat(a.get("yaw")),
            Float.parseFloat(a.get("pitch"))
        );
    }

    private static Function<ActionContext, MinecraftLocation> location(
        ActionNode n,
        ActionCompiler.Compilation c
    ) {
        var prepared = PacketLocations.compile(n, c);
        return ctx -> prepared.apply(ctx).apply(base(ctx));
    }

    private static boolean bool(String v) {
        if (!v.equalsIgnoreCase("true") && !v.equalsIgnoreCase("false")) {
            throw new IllegalArgumentException("Invalid boolean");
        }
        return Boolean.parseBoolean(v);
    }

    private static CompletionStage<ActionInstruction.Result> done(CompletionStage<Void> result) {
        return result.thenApply(v -> ActionInstruction.Result.CONTINUE);
    }

    private static int integer(double v, int min, int max) {
        if (v != (int) v || v < min || v > max) {
            throw new IllegalArgumentException("Integer outside bounds");
        }
        return (int) v;
    }

    private static int color(double v) {
        return integer(v, 0, 255);
    }

    private static final Set<String> MODIFIERS = Set.of(
        "text",
        "name",
        "display-name",
        "custom-name",
        "invisible",
        "glowing",
        "name-visible",
        "custom-name-visible",
        "location",
        "scale",
        "silent",
        "no-gravity",
        "item",
        "block",
        "helmet",
        "skin",
        "skull"
    );

    private static String canonical(String name) {
        return switch (name.toLowerCase(Locale.ROOT).replace('_', '-')) {
        case "display-name", "custom-name" -> "name";
        case "custom-name-visible" -> "name-visible";
        case "skull" -> "skin";
        default -> name.toLowerCase(Locale.ROOT).replace('_', '-');
        };
    }

    private record Change(
        String property,
        Function<ActionContext, ?> value
    ) {}

    private ActionInstruction mutation(ActionNode n, ActionCompiler.Compilation c, String forced) {
        var keys = new HashSet<>(MODIFIERS);
        keys.addAll(PacketAppearance.KEYS);
        keys.addAll(Set.of("id", "with-id", "property", "attribute", "value"));
        only(n, keys.toArray(String[]::new));
        var alias = alias(n, c);
        var changes = new LinkedHashMap<String, String>();
        String explicit = n.get("property", n.get("attribute", forced == null ? "" : forced));
        if (!explicit.isEmpty() && !canonical(explicit).equals("location")) {
            changes.put(canonical(explicit), n.get("value", n.payload()));
        }
        for (String property : MODIFIERS) {
            if (n.attributes().containsKey(property) && !property.equals("location")) {
                String key = canonical(property), value = n.get(property, "");
                if (value.equals("true") && n.attributes().containsKey("value")) {
                    value = n.get("value", "");
                }
                if (changes.putIfAbsent(key, value) != null) {
                    throw new IllegalArgumentException("Duplicate packet property " + key);
                }
            }
        }
        boolean relocate = canonical(explicit).equals("location")
            || PacketLocations.present(n)
            || n.attributes().containsKey("location");
        if (changes.isEmpty() && !relocate && !PacketAppearance.present(n)) {
            throw new IllegalArgumentException("Missing packet mutation");
        }
        var compiled = new ArrayList<Change>();
        for (var entry : changes.entrySet()) {
            var k = entry.getKey();
            var v = entry.getValue();
            if (!MODIFIERS.contains(k)) {
                throw new IllegalArgumentException("Unknown packet property " + k);
            }
            Function<ActionContext, ?> fn = switch (k) {
            case "scale" -> numeric(c, v);
            case "skin" -> {
                var text = c.text(v);
                yield ctx -> texture(text.apply(ctx).plain(), skins);
            }
            case "name", "text" -> c.text(v);
            case "invisible", "glowing", "name-visible", "silent", "no-gravity" -> {
                var text = c.text(v);
                yield ctx -> bool(text.apply(ctx).plain());
            }
            default -> {
                var text = c.text(v);
                yield ctx -> content(text.apply(ctx).plain());
            }
            };
            compiled.add(new Change(k, fn));
        }
        var position = PacketLocations.compile(n, c);
        var extraAppearance = PacketAppearance.compile(n, c);
        return ctx -> {
            String identifier = claim(alias.apply(ctx));
            UUID entityId = ctx.claimed(identifier)
                .orElseThrow(() -> new IllegalStateException("Unknown packet alias"));
            var resolved = new HashMap<String, Object>();
            for (var change : compiled) {
                resolved.put(change.property(), change.value().apply(ctx));
            }
            var where = relocate ? position.apply(ctx) : null;
            var actor = relocate ? base(ctx) : null;
            var patch = extraAppearance.apply(ctx);
            return () -> {
                port.check(ctx);
                if (!ctx.claimed(identifier).filter(entityId::equals).isPresent()) {
                    return CompletableFuture.completedFuture(ActionInstruction.Result.CONTINUE);
                }
                var viewers = port.viewers(ctx, entityId);
                if (viewers.isEmpty()) {
                    throw new IllegalStateException("Expired packet entity");
                }
                var updates = new LinkedHashMap<UUID, VirtualEntity>();
                for (UUID viewer : viewers) {
                    var old = port.current(viewer, entityId)
                        .orElseThrow(
                            () -> new IllegalStateException(
                                "Unknown or expired packet entity"
                            )
                        );
                    updates.put(viewer, apply(old, resolved, where, actor, patch));
                }
                return done(
                    all(
                        updates.entrySet().stream()
                            .map(e -> port.update(e.getKey(), e.getValue()))
                            .toList()
                    )
                );
            };
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> T get(Map<String, Object> changes, String key, T fallback) {
        return (T) changes.getOrDefault(key, fallback);
    }

    private static VirtualEntity apply(
        VirtualEntity old,
        Map<String, Object> changes,
        PacketLocations.Prepared where,
        MinecraftLocation actor,
        java.util.function.UnaryOperator<VirtualEntity.Appearance> patch
    ) {
        var a = old.appearance();
        var skin = get(changes, "skin", a.skin());
        var item = get(changes, "item", a.item());
        var helmet = get(changes, "helmet", a.helmet());
        if (changes.containsKey("skin") && skin.isPresent()) {
            if (old.kind() == VirtualEntity.Kind.ARMOR_STAND) {
                helmet = Optional.of(HEAD);
            }
            if (old.kind() == VirtualEntity.Kind.ITEM_DISPLAY) {
                item = Optional.of(HEAD);
            }
        }
        double scale = get(changes, "scale", a.scale());
        var transform = a.transform();
        if (changes.containsKey("scale")) {
            transform = transform.map(
                t -> new VirtualEntity.Transform(
                    t.translation(),
                    new VirtualEntity.Vec(
                        (float) scale,
                        (float) scale,
                        (float) scale
                    ),
                    t.left(),
                    t.right(),
                    t.delay(),
                    t.duration(),
                    t.teleportDuration()
                )
            );
        }
        var appearance = patch.apply(
            new VirtualEntity.Appearance(
                get(changes, "silent", a.silent()),
                get(changes, "no-gravity", a.noGravity()),
                scale,
                item,
                get(changes, "block", a.block()),
                helmet,
                skin,
                a.equipment(),
                a.hitbox(),
                transform
            )
        );
        Optional<Text> name = changes.containsKey("text")
            ? Optional.of(get(changes, "text", Text.plain("")))
            : changes.containsKey("name")
                ? Optional.of(get(changes, "name", Text.plain("")))
                : old.name();
        return new VirtualEntity(
            old.id(),
            old.kind(),
            where == null
                ? old.location()
                : where.apply(where.legacy() ? old.location() : actor),
            get(changes, "invisible", old.invisible()),
            get(changes, "glowing", old.glowing()),
            name,
            get(changes, "name-visible", old.nameVisible()),
            appearance
        );
    }

    private static final Map<String, Integer> EVENTS = Map.ofEntries(
        Map.entry("CLICK1", 1000),
        Map.entry("CLICK2", 1001),
        Map.entry("BOW_FIRE", 1002),
        Map.entry("DOOR_TOGGLE", 1003),
        Map.entry("EXTINGUISH", 1004),
        Map.entry("SMOKE", 2000),
        Map.entry("BLOCK_BREAK", 2001),
        Map.entry("POTION_BREAK", 2002),
        Map.entry("ENDER_SIGNAL", 2003),
        Map.entry("MOBSPAWNER_FLAMES", 2004),
        Map.entry("BONEMEAL_GROW", 2005),
        Map.entry("DRAGON_BREATH", 2006),
        Map.entry("INSTANT_POTION_BREAK", 2007)
    );

    static int eventId(String value) {
        String key = value.strip().toUpperCase(Locale.ROOT).replace('-', '_');
        Integer named = EVENTS.get(key);
        if (named != null) {
            return named;
        }
        try {
            return integer(Integer.parseInt(key), 1000, 3999);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Unknown level event " + value, e);
        }
    }

    public List<ActionCompiler.Definition> definitions() {
        return List.of(
            new ActionCompiler.Definition(
                "create-packet-entity",
                Set.of("packet-create", "packet-entity", "spawn-packet-entity"),
                (n, c) -> {
                    var keys = new HashSet<>(PacketAppearance.KEYS);
                    keys.addAll(
                        Set.of(
                            "id",
                            "with-id",
                            "type",
                            "name",
                            "text",
                            "invisible",
                            "glowing",
                            "name-visible",
                            "ttl",
                            "silent",
                            "no-gravity",
                            "scale",
                            "item",
                            "block",
                            "helmet",
                            "skin",
                            "audience",
                            "for",
                            "radius",
                            "vertical",
                            "vertical-radius"
                        )
                    );
                    only(n, keys.toArray(String[]::new));
                    var alias = alias(n, c);
                    var kindTemplate = c.text(n.get("type", "ARMOR_STAND"));
                    var locate = location(n, c);
                    var audience = audience(n, c, locate);
                    var display = c.text(n.get("text", n.get("name", "")));
                    var ttl = c.delay(n.get("ttl", "30s"));
                    boolean invisible = bool(n.get("invisible", "false")),
                        glowing = bool(n.get("glowing", "false")),
                        visible = bool(n.get("name-visible", "true"));
                    var scale = numeric(c, n.get("scale", "1"));
                    var extraAppearance = PacketAppearance.compile(n, c);
                    var item = c.text(n.get("item", ""));
                    var block = c.text(n.get("block", ""));
                    var helmet = c.text(n.get("helmet", ""));
                    var skin = c.text(n.get("skin", ""));
                    boolean silent = bool(n.get("silent", "false")),
                        noGravity = bool(n.get("no-gravity", "true"));
                    return ctx -> {
                        var kind = VirtualEntity.Kind.valueOf(
                            kindTemplate
                                .apply(ctx)
                                .plain()
                                .toUpperCase(Locale.ROOT)
                                .replace('-', '_')
                                .replace("MINECRAFT:", "")
                        );
                        var name = display.apply(ctx);
                        var texture = texture(skin.apply(ctx).plain(), skins);
                        var held = content(item.apply(ctx).plain());
                        var hat = content(helmet.apply(ctx).plain());
                        if (texture.isPresent()) {
                            if (kind == VirtualEntity.Kind.ARMOR_STAND && hat.isEmpty()) {
                                hat = Optional.of(HEAD);
                            }
                            if (kind == VirtualEntity.Kind.ITEM_DISPLAY && held.isEmpty()) {
                                held = Optional.of(HEAD);
                            }
                        }
                        var appearance = extraAppearance
                            .apply(ctx)
                            .apply(
                                new VirtualEntity.Appearance(
                                    silent,
                                    noGravity,
                                    scale.apply(ctx),
                                    held,
                                    content(block.apply(ctx).plain()),
                                    hat,
                                    texture
                                )
                            );
                        String key = claim(alias.apply(ctx));
                        var generation = ctx.reserveClaim(key);
                        var entity = new VirtualEntity(
                            generation,
                            kind,
                            locate.apply(ctx),
                            invisible,
                            glowing,
                            kind == VirtualEntity.Kind.TEXT_DISPLAY
                                || !name.plain().isEmpty()
                                    ? Optional.of(name)
                                    : Optional.empty(),
                            visible,
                            appearance
                        );
                        var lifetime = ttl.resolve(ctx);
                        var viewers = audience.apply(ctx);
                        return () -> {
                            port.check(ctx);
                            ctx.onCancel(
                                () -> all(
                                    viewers.stream()
                                        .map(
                                            v -> port.destroy(
                                                v.id(),
                                                entity
                                                    .id()
                                            )
                                        )
                                        .toList()
                                )
                            );
                            return done(
                                all(
                                    viewers.stream()
                                        .map(
                                            v -> port.spawn(
                                                v.id(),
                                                v.session(),
                                                entity,
                                                lifetime
                                            )
                                        )
                                        .toList()
                                )
                                    .handle((value, error) -> error)
                                    .thenCompose(
                                        error -> {
                                            if (error != null
                                                || ctx.cancelled()) {
                                                return all(
                                                    viewers.stream()
                                                        .map(
                                                            v -> port
                                                                .destroy(
                                                                    v
                                                                        .id(),
                                                                    entity
                                                                        .id()
                                                                )
                                                        )
                                                        .toList()
                                                )
                                                    .thenCompose(
                                                        v -> error == null
                                                            ? CompletableFuture
                                                                .completedFuture(
                                                                    null
                                                                )
                                                            : CompletableFuture
                                                                .failedFuture(
                                                                    error
                                                                )
                                                    );
                                            }
                                            return CompletableFuture
                                                .completedFuture(null);
                                        }
                                    )
                            );
                        };
                    };
                },
                true
            ),
            new ActionCompiler.Definition(
                "set-packet-entity",
                Set.of("packet-set", "set-packet-entity-attribute"),
                (n, c) -> mutation(n, c, null),
                true,
                true
            ),
            new ActionCompiler.Definition(
                "set-packet-entity-display-name",
                Set.of(),
                (n, c) -> mutation(n, c, "name"),
                true,
                true
            ),
            new ActionCompiler.Definition(
                "set-packet-entity-custom-name-visible",
                Set.of(),
                (n, c) -> mutation(n, c, "name-visible"),
                true,
                true
            ),
            new ActionCompiler.Definition(
                "set-packet-entity-location",
                Set.of(),
                (n, c) -> mutation(n, c, "location"),
                true,
                true
            ),
            new ActionCompiler.Definition(
                "set-packet-entity-skull",
                Set.of(),
                (n, c) -> mutation(n, c, "skin"),
                true,
                true
            ),
            new ActionCompiler.Definition(
                "destroy-packet-entity",
                Set.of("packet-destroy"),
                (n, c) -> {
                    n.only("id", "with-id", "async");
                    if (n.attributes().containsKey("async")) {
                        bool(n.get("async", "true"));
                    }
                    var alias = alias(n, c);
                    return ctx -> {
                        String key = alias.apply(ctx);
                        UUID logical = id(ctx, key);
                        return () -> {
                            port.check(ctx);
                            if (!ctx.claimed(claim(key))
                                .filter(logical::equals)
                                .isPresent()) {
                                return CompletableFuture.completedFuture(
                                    ActionInstruction.Result.CONTINUE
                                );
                            }
                            return done(
                                all(
                                    port.viewers(ctx, logical).stream()
                                        .map(v -> port.destroy(v, logical))
                                        .toList()
                                )
                                    .thenRun(
                                        () -> ctx.release(
                                            claim(key),
                                            logical
                                        )
                                    )
                            );
                        };
                    };
                },
                true,
                true
            ),
            new ActionCompiler.Definition(
                "particle",
                Set.of("packet-particle"),
                (n, c) -> {
                    only(
                        n,
                        "type",
                        "name",
                        "count",
                        "spread",
                        "speed",
                        "extra",
                        "offset-x",
                        "offset-y",
                        "offset-z",
                        "force",
                        "red",
                        "green",
                        "blue",
                        "alpha",
                        "to-red",
                        "to-green",
                        "to-blue",
                        "size",
                        "block",
                        "item",
                        "power",
                        "roll",
                        "ticks",
                        "target-x",
                        "target-y",
                        "target-z",
                        "audience",
                        "for",
                        "radius",
                        "vertical",
                        "vertical-radius",
                        "shape",
                        "samples",
                        "shape-radius",
                        "length",
                        "height",
                        "turns"
                    );
                    var name = c.text(
                        n.get(
                            "type",
                            n.get(
                                "name",
                                n.payload().isBlank()
                                    ? "END_ROD"
                                    : n.payload()
                            )
                        )
                    );
                    var locate = location(n, c);
                    var audience = audience(n, c, locate);
                    var count = numeric(c, n.get("count", "1"));
                    var spreadX = numeric(c, n.get("offset-x", n.get("spread", "0")));
                    var spreadY = numeric(c, n.get("offset-y", n.get("spread", "0")));
                    var spreadZ = numeric(c, n.get("offset-z", n.get("spread", "0")));
                    var speed = numeric(c, n.get("speed", n.get("extra", "0")));
                    var red = numeric(c, n.get("red", "255"));
                    var green = numeric(c, n.get("green", "0"));
                    var blue = numeric(c, n.get("blue", "0"));
                    var alpha = numeric(c, n.get("alpha", "255"));
                    var toRed = numeric(c, n.get("to-red", "255"));
                    var toGreen = numeric(c, n.get("to-green", "255"));
                    var toBlue = numeric(c, n.get("to-blue", "255"));
                    var size = numeric(c, n.get("size", "1"));
                    var roll = numeric(c, n.get("roll", "0"));
                    var power = numeric(c, n.get("power", "1"));
                    var ticks = numeric(c, n.get("ticks", "20"));
                    var tx = numeric(c, n.get("target-x", "0"));
                    var ty = numeric(c, n.get("target-y", "0"));
                    var tz = numeric(c, n.get("target-z", "0"));
                    var block = c.text(n.get("block", ""));
                    var item = c.text(n.get("item", ""));
                    var shape = ParticleGeometry.Shape.valueOf(
                        n.get("shape", "POINT").toUpperCase(Locale.ROOT)
                    );
                    var samples = numeric(
                        c,
                        n.get(
                            "samples",
                            shape == ParticleGeometry.Shape.POINT
                                ? "1"
                                : "16"
                        )
                    );
                    var sr = numeric(c, n.get("shape-radius", "1"));
                    var length = numeric(c, n.get("length", "1"));
                    var height = numeric(c, n.get("height", "1"));
                    var turns = numeric(c, n.get("turns", "1"));
                    boolean force = bool(n.get("force", "false"));
                    return ctx -> {
                        var l = locate.apply(ctx);
                        var viewers = audience.apply(ctx);
                        int amount = integer(count.apply(ctx), 0, 512);
                        float sx = (float) bound(spreadX.apply(ctx), 16),
                            sy = (float) bound(spreadY.apply(ctx), 16),
                            sz = (float) bound(spreadZ.apply(ctx), 16),
                            v = (float) bound(speed.apply(ctx), 10);
                        if (sx < 0 || sy < 0 || sz < 0 || v < 0) {
                            throw new IllegalArgumentException("Negative particle value");
                        }
                        var data = new PacketParticles.Data(
                            name.apply(ctx).plain(),
                            block.apply(ctx).plain(),
                            item.apply(ctx).plain(),
                            color(red.apply(ctx)),
                            color(green.apply(ctx)),
                            color(blue.apply(ctx)),
                            color(alpha.apply(ctx)),
                            color(toRed.apply(ctx)),
                            color(toGreen.apply(ctx)),
                            color(toBlue.apply(ctx)),
                            size.apply(ctx).floatValue(),
                            roll.apply(ctx).floatValue(),
                            power.apply(ctx).floatValue(),
                            integer(ticks.apply(ctx), 0, 1200),
                            tx.apply(ctx),
                            ty.apply(ctx),
                            tz.apply(ctx)
                        );
                        var points = ParticleGeometry.points(
                            shape,
                            l,
                            integer(samples.apply(ctx), 1, 128),
                            sr.apply(ctx),
                            length.apply(ctx),
                            height.apply(ctx),
                            turns.apply(ctx)
                        );
                        long packets = (long) viewers.size() * points.size();
                        if (packets > 4096 || packets * Math.max(1, amount) > 131072) {
                            throw new IllegalArgumentException(
                                "Particle audience/geometry capacity"
                            );
                        }
                        return () -> {
                            port.check(ctx);
                            for (var point : points) {
                                for (var viewer : viewers) {
                                    ctx.check();
                                    port.particle(
                                        viewer.id(),
                                        viewer.session(),
                                        l.world(),
                                        new WrapperPlayServerParticle(
                                            data.create(point),
                                            force,
                                            new Vector3d(
                                                point.x(),
                                                point.y(),
                                                point.z()
                                            ),
                                            new Vector3f(sx, sy, sz),
                                            v,
                                            amount
                                        )
                                    );
                                }
                            }
                            return CompletableFuture.completedFuture(
                                ActionInstruction.Result.CONTINUE
                            );
                        };
                    };
                },
                true
            ),
            new ActionCompiler.Definition(
                "world-effect",
                Set.of("play-effect", "packet-effect", "effect"),
                (n, c) -> {
                    only(
                        n,
                        "id",
                        "type",
                        "name",
                        "data",
                        "global",
                        "audience",
                        "for",
                        "radius",
                        "vertical",
                        "vertical-radius"
                    );
                    var locate = location(n, c);
                    var audience = audience(n, c, locate);
                    var effect = c.text(
                        n.get(
                            "id",
                            n.get(
                                "type",
                                n.get(
                                    "name",
                                    n.payload().isBlank()
                                        ? "ENDER_SIGNAL"
                                        : n.payload()
                                )
                            )
                        )
                    );
                    var data = numeric(c, n.get("data", "0"));
                    boolean global = bool(n.get("global", "false"));
                    return ctx -> {
                        var l = locate.apply(ctx);
                        var viewers = audience.apply(ctx);
                        int event = eventId(effect.apply(ctx).plain()),
                            d = integer(
                                data.apply(ctx),
                                Integer.MIN_VALUE,
                                Integer.MAX_VALUE
                            );
                        return () -> {
                            port.check(ctx);
                            for (var viewer : viewers) {
                                port.effect(
                                    viewer.id(),
                                    viewer.session(),
                                    l.world(),
                                    new WrapperPlayServerEffect(
                                        event,
                                        new Vector3i(
                                            (int) Math.floor(l.x()),
                                            (int) Math.floor(l.y()),
                                            (int) Math.floor(l.z())
                                        ),
                                        d,
                                        global
                                    )
                                );
                            }
                            return CompletableFuture.completedFuture(
                                ActionInstruction.Result.CONTINUE
                            );
                        };
                    };
                },
                true
            )
        );
    }
}
