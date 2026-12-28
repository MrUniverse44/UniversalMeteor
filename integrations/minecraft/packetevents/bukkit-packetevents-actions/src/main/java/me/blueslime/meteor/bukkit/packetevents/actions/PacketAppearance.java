package me.blueslime.meteor.bukkit.packetevents.actions;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.actions.compiler.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.expressions.api.Expression.Type;
import me.blueslime.meteor.minecraft.virtualentities.api.VirtualEntity;
import java.util.*;
import java.util.function.*;

/** Typed equipment, interaction hitbox and display transforms captured when a step is prepared. */
final class PacketAppearance {
    static final Set<String> KEYS = Set.of(
        "main-hand",
        "off-hand",
        "boots",
        "leggings",
        "chest-plate",
        "hitbox-width",
        "hitbox-height",
        "response",
        "translation",
        "scale-vector",
        "left-rotation",
        "right-rotation",
        "interpolation-delay",
        "interpolation-duration",
        "teleport-duration"
    );

    static boolean present(ActionNode n) {
        return n.attributes().keySet().stream().anyMatch(KEYS::contains);
    }

    private record Patch(
        Map<VirtualEntity.Equipment, Optional<NamespacedKey>> items,
        Float width,
        Float height,
        Boolean response,
        VirtualEntity.Vec translation,
        VirtualEntity.Vec scale,
        VirtualEntity.Rotation left,
        VirtualEntity.Rotation right,
        Integer delay,
        Integer duration,
        Integer teleport
    ) {
        VirtualEntity.Appearance apply(VirtualEntity.Appearance old) {
            var equipment = new EnumMap<VirtualEntity.Equipment, NamespacedKey>(
                VirtualEntity.Equipment.class
            );
            equipment.putAll(old.equipment());
            items.forEach(
                (slot, value) -> {
                    if (value.isPresent()) {
                        equipment.put(slot, value.orElseThrow());
                    } else {
                        equipment.remove(slot);
                    }
                }
            );
            var h = old.hitbox();
            var hit = new VirtualEntity.Hitbox(
                width == null ? h.width() : width,
                height == null ? h.height() : height,
                response == null ? h.response() : response
            );
            var transformed = old.transform();
            if (translation != null
                || scale != null
                || left != null
                || right != null
                || delay != null
                || duration != null
                || teleport != null) {
                float size = (float) old.scale();
                var prior = transformed.orElseGet(
                    () -> new VirtualEntity.Transform(
                        new VirtualEntity.Vec(0, 0, 0),
                        new VirtualEntity.Vec(size, size, size),
                        VirtualEntity.Rotation.identity(),
                        VirtualEntity.Rotation.identity(),
                        0,
                        0,
                        0
                    )
                );
                transformed = Optional.of(
                    new VirtualEntity.Transform(
                        translation == null ? prior.translation() : translation,
                        scale == null ? prior.scale() : scale,
                        left == null ? prior.left() : left,
                        right == null ? prior.right() : right,
                        delay == null ? prior.delay() : delay,
                        duration == null ? prior.duration() : duration,
                        teleport == null ? prior.teleportDuration() : teleport
                    )
                );
            }
            return new VirtualEntity.Appearance(
                old.silent(),
                old.noGravity(),
                old.scale(),
                old.item(),
                old.block(),
                old.helmet(),
                old.skin(),
                equipment,
                hit,
                transformed
            );
        }
    }

    static Function<ActionContext, UnaryOperator<VirtualEntity.Appearance>> compile(
        ActionNode n,
        ActionCompiler.Compilation c
    ) {
        var equipment = new EnumMap<VirtualEntity.Equipment, Function<ActionContext, String>>(
            VirtualEntity.Equipment.class
        );
        for (var slot : VirtualEntity.Equipment.values()) {
            String key = slot.name().toLowerCase(Locale.ROOT).replace('_', '-');
            if (n.attributes().containsKey(key)) {
                var t = c.text(n.get(key, ""));
                equipment.put(slot, ctx -> t.apply(ctx).plain());
            }
        }
        var width = number(n, c, "hitbox-width");
        var height = number(n, c, "hitbox-height");
        Boolean response = null;
        if (n.attributes().containsKey("response")) {
            String value = n.get("response", "");
            if (!value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false")) {
                throw new IllegalArgumentException("Invalid interaction response");
            }
            response = Boolean.parseBoolean(value);
        }
        Boolean responsive = response;
        var translation = vector(n, c, "translation");
        var scale = vector(n, c, "scale-vector");
        var left = rotation(n, c, "left-rotation");
        var right = rotation(n, c, "right-rotation");
        var delay = number(n, c, "interpolation-delay");
        var duration = number(n, c, "interpolation-duration");
        var teleport = number(n, c, "teleport-duration");
        return ctx -> {
            var items = new EnumMap<VirtualEntity.Equipment, Optional<NamespacedKey>>(
                VirtualEntity.Equipment.class
            );
            equipment.forEach(
                (key, f) -> {
                    String value = f.apply(ctx).strip().toLowerCase(Locale.ROOT);
                    items.put(
                        key,
                        value.isEmpty()
                            ? Optional.empty()
                            : Optional.of(
                                NamespacedKey.parse(
                                    value.contains(":")
                                        ? value
                                        : "minecraft:" + value
                                )
                            )
                    );
                }
            );
            var patch = new Patch(
                Map.copyOf(items),
                f(width, ctx),
                f(height, ctx),
                responsive,
                translation.apply(ctx),
                scale.apply(ctx),
                left.apply(ctx),
                right.apply(ctx),
                i(delay, ctx),
                i(duration, ctx),
                i(teleport, ctx)
            );
            return patch::apply;
        };
    }

    private static Function<ActionContext, Double> number(
        ActionNode n,
        ActionCompiler.Compilation c,
        String key
    ) {
        return n.attributes().containsKey(key) ? number(c, n.required(key)) : null;
    }

    private static Function<ActionContext, Double> number(
        ActionCompiler.Compilation c,
        String raw
    ) {
        var v = c.value(raw, Type.NUMBER);
        return ctx -> v.apply(ctx).number().doubleValue();
    }

    private static Float f(Function<ActionContext, Double> n, ActionContext c) {
        return n == null ? null : n.apply(c).floatValue();
    }

    private static Integer i(Function<ActionContext, Double> n, ActionContext c) {
        if (n == null) {
            return null;
        }
        double v = n.apply(c);
        if (v != (int) v) {
            throw new IllegalArgumentException("Transform ticks must be integer");
        }
        return (int) v;
    }

    private static List<Function<ActionContext, Double>> array(
        ActionNode n,
        ActionCompiler.Compilation c,
        String key,
        int len
    ) {
        if (!n.attributes().containsKey(key)) {
            return List.of();
        }
        String[] values = n.required(key).split(";", -1);
        if (values.length != len) {
            throw new IllegalArgumentException(
                key + " requires " + len + " semicolon-separated values"
            );
        }
        return Arrays.stream(values).map(s -> number(c, s.strip())).toList();
    }

    private static Function<ActionContext, VirtualEntity.Vec> vector(
        ActionNode n,
        ActionCompiler.Compilation c,
        String key
    ) {
        var a = array(n, c, key, 3);
        return ctx -> a.isEmpty()
            ? null
            : new VirtualEntity.Vec(
                f(a.get(0), ctx),
                f(a.get(1), ctx),
                f(a.get(2), ctx)
            );
    }

    private static Function<ActionContext, VirtualEntity.Rotation> rotation(
        ActionNode n,
        ActionCompiler.Compilation c,
        String key
    ) {
        var a = array(n, c, key, 4);
        return ctx -> a.isEmpty()
            ? null
            : new VirtualEntity.Rotation(
                f(a.get(0), ctx),
                f(a.get(1), ctx),
                f(a.get(2), ctx),
                f(a.get(3), ctx)
            );
    }
}
