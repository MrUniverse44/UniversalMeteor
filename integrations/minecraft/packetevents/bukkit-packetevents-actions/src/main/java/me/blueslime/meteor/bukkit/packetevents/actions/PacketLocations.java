package me.blueslime.meteor.bukkit.packetevents.actions;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.actions.compiler.*;
import me.blueslime.meteor.expressions.api.Expression.Type;
import me.blueslime.meteor.minecraft.model.MinecraftLocation;
import java.util.*;
import java.util.function.Function;

/**
 * Compiles legacy absolute coordinates and grouped relative offsets without parsing on the effect
 * tick.
 */
final class PacketLocations {
    static final Set<String> KEYS = Set.of(
        "dx",
        "dy",
        "dz",
        "yaw",
        "pitch",
        "location-x",
        "location-y",
        "location-z",
        "location-yaw",
        "location-pitch",
        "location-x-y-z",
        "location-x-y-z-yaw-pitch",
        "location-x-y-z-pitch-yaw",
        "offset-x-y-z"
    );

    record Prepared(
        Double x,
        Double y,
        Double z,
        Float yaw,
        Float pitch,
        boolean relative,
        boolean legacy
    ) {
        MinecraftLocation apply(MinecraftLocation origin) {
            double xx = x == null ? origin.x() : relative ? origin.x() + x : x,
                yy = y == null ? origin.y() : relative ? origin.y() + y : y,
                zz = z == null ? origin.z() : relative ? origin.z() + z : z;
            if (Math.abs(xx) > 30_000_000
                || Math.abs(yy) > 30_000_000
                || Math.abs(zz) > 30_000_000) {
                throw new IllegalArgumentException("Location outside protocol bounds");
            }
            return new MinecraftLocation(
                origin.world(),
                xx,
                yy,
                zz,
                yaw == null ? origin.yaw() : yaw,
                pitch == null ? origin.pitch() : pitch
            );
        }
    }

    static boolean present(ActionNode node) {
        return node.attributes().keySet().stream().anyMatch(KEYS::contains);
    }

    static Function<ActionContext, Prepared> compile(
        ActionNode node,
        ActionCompiler.Compilation c
    ) {
        boolean delta = node.attributes().keySet().stream().anyMatch(Set.of("dx", "dy", "dz")::contains);
        var groups = List.of(
            "location-x-y-z",
            "location-x-y-z-yaw-pitch",
            "location-x-y-z-pitch-yaw",
            "offset-x-y-z"
        )
            .stream()
            .filter(node.attributes()::containsKey)
            .toList();
        boolean legacy = node.attributes().keySet().stream()
            .anyMatch(k -> k.startsWith("location-") || k.equals("offset-x-y-z"));
        if (groups.size() > 1 || delta && legacy) {
            throw new IllegalArgumentException("Conflicting location forms");
        }
        String group = groups.isEmpty() ? null : groups.getFirst();
        String[] coords = group == null ? new String[0] : node.required(group).split(";", -1);
        if (group != null
            && coords.length != (group.contains("yaw") || group.contains("pitch") ? 5 : 3)) {
            throw new IllegalArgumentException("Invalid grouped location size");
        }
        boolean relative = delta || "offset-x-y-z".equals(group);
        var x = num(
            c,
            node.get(
                delta ? "dx" : "location-x",
                coords.length > 0 ? coords[0].strip() : null
            )
        );
        var y = num(
            c,
            node.get(
                delta ? "dy" : "location-y",
                coords.length > 0 ? coords[1].strip() : null
            )
        );
        var z = num(
            c,
            node.get(
                delta ? "dz" : "location-z",
                coords.length > 0 ? coords[2].strip() : null
            )
        );
        String yaw = coords.length == 5
            ? coords[group.endsWith("pitch-yaw") ? 4 : 3].strip()
            : null,
            pitch = coords.length == 5
                ? coords[group.endsWith("pitch-yaw") ? 3 : 4].strip()
                : null;
        var heading = num(c, node.get("yaw", node.get("location-yaw", yaw)));
        var tilt = num(c, node.get("pitch", node.get("location-pitch", pitch)));
        return ctx -> new Prepared(
            resolve(x, ctx, relative ? 1024 : 30_000_000),
            resolve(y, ctx, relative ? 1024 : 30_000_000),
            resolve(z, ctx, relative ? 1024 : 30_000_000),
            angle(heading, ctx, 360),
            angle(tilt, ctx, 90),
            relative,
            legacy
        );
    }

    private static Function<ActionContext, Double> num(ActionCompiler.Compilation c, String raw) {
        if (raw == null) {
            return null;
        }
        var value = c.value(raw, Type.NUMBER);
        return ctx -> value.apply(ctx).number().doubleValue();
    }

    private static Double resolve(
        Function<ActionContext, Double> function,
        ActionContext ctx,
        double max
    ) {
        if (function == null) {
            return null;
        }
        double d = function.apply(ctx);
        if (!Double.isFinite(d) || Math.abs(d) > max) {
            throw new IllegalArgumentException("Location outside bounds");
        }
        return d;
    }

    private static Float angle(Function<ActionContext, Double> f, ActionContext ctx, double max) {
        Double v = resolve(f, ctx, max);
        return v == null ? null : v.floatValue();
    }
}
