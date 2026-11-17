package me.blueslime.meteor.paper.extras.actions.list.packet;

import me.blueslime.meteor.paper.extras.actions.compiler.ActionCompileContext;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionNode;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;
import me.blueslime.meteor.paper.extras.runtime.context.ContextKeys;
import me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext;
import me.blueslime.meteor.paper.extras.runtime.context.LocationSnapshot;

import java.time.Duration;
import java.util.UUID;
import java.util.function.Function;

final class PacketActionValues {
    private PacketActionValues() { }

    static RuntimeValue<String> string(ActionNode node, ActionCompileContext compile,
                                       String key, String fallback) {
        return compile.values().compileString(node.attribute(key, fallback));
    }

    static RuntimeValue<Duration> after(ActionNode node, ActionCompileContext compile) {
        if (node.attribute("at") != null && node.attribute("after") != null)
            throw new IllegalArgumentException("Use either at= or after=, not both");
        return compile.values().compileDuration(node.attribute("at", node.attribute("after", "0ms")));
    }

    static RuntimeValue<LocationSnapshot> location(ActionNode node, ActionCompileContext compile,
                                                    boolean allowAbsent) {
        return location(node, compile, allowAbsent, PacketActionValues::base);
    }

    static RuntimeValue<LocationSnapshot> location(ActionNode node, ActionCompileContext compile,
                                                    boolean allowAbsent,
                                                    Function<ExecutionContext, LocationSnapshot> origin) {
        String coordinates = node.attribute("location-x-y-z");
        String withYawPitch = node.attribute("location-x-y-z-yaw-pitch");
        String withPitchYaw = node.attribute("location-x-y-z-pitch-yaw");
        String offset = node.attribute("offset-x-y-z");
        String x = node.attribute("location-x");
        String y = node.attribute("location-y");
        String z = node.attribute("location-z");
        String yaw = node.attribute("location-yaw");
        String pitch = node.attribute("location-pitch");
        if (coordinates == null && withYawPitch == null && withPitchYaw == null &&
                offset == null && x == null && y == null && z == null && yaw == null && pitch == null) {
            return allowAbsent ? context -> null : origin::apply;
        }
        boolean relative = offset != null;
        String values = withYawPitch != null ? withYawPitch : withPitchYaw != null ? withPitchYaw
                : coordinates != null ? coordinates : offset;
        // Splitting and numeric parsing happen at compile time, not once per frame.
        RuntimeValue<Double>[] components = null;
        if (values != null) {
            String[] parts = values.split(";", -1);
            if (parts.length != 3 && parts.length != 5)
                throw new IllegalArgumentException("Location must contain x;y;z or x;y;z;yaw;pitch");
            @SuppressWarnings("unchecked")
            RuntimeValue<Double>[] compiled = new RuntimeValue[parts.length];
            for (int i = 0; i < parts.length; i++) compiled[i] = compile.values().compileDouble(parts[i].trim());
            components = compiled;
        }
        RuntimeValue<Double>[] parsed = components;
        RuntimeValue<Double> rx = x == null ? null : compile.values().compileDouble(x);
        RuntimeValue<Double> ry = y == null ? null : compile.values().compileDouble(y);
        RuntimeValue<Double> rz = z == null ? null : compile.values().compileDouble(z);
        RuntimeValue<Double> rh = yaw == null ? null : compile.values().compileDouble(yaw);
        RuntimeValue<Double> rt = pitch == null ? null : compile.values().compileDouble(pitch);
        return context -> {
            LocationSnapshot initial = origin.apply(context);
            double xx = initial.x(), yy = initial.y(), zz = initial.z();
            float heading = initial.yaw(), tilt = initial.pitch();
            if (parsed != null) {
                xx = parsed[0].resolve(context); yy = parsed[1].resolve(context); zz = parsed[2].resolve(context);
                if (parsed.length == 5) {
                    if (withPitchYaw != null) {
                        tilt = parsed[3].resolve(context).floatValue();
                        heading = parsed[4].resolve(context).floatValue();
                    } else {
                        heading = parsed[3].resolve(context).floatValue();
                        tilt = parsed[4].resolve(context).floatValue();
                    }
                }
            }
            if (rx != null) xx = rx.resolve(context);
            if (ry != null) yy = ry.resolve(context);
            if (rz != null) zz = rz.resolve(context);
            if (rh != null) heading = rh.resolve(context).floatValue();
            if (rt != null) tilt = rt.resolve(context).floatValue();
            if (relative) { xx += initial.x(); yy += initial.y(); zz += initial.z(); }
            if (!Double.isFinite(xx) || !Double.isFinite(yy) || !Double.isFinite(zz)
                    || !Float.isFinite(heading) || !Float.isFinite(tilt))
                throw new IllegalArgumentException("Location values must be finite");
            return new LocationSnapshot(initial.worldId(), xx, yy, zz, heading, tilt);
        };
    }

    static LocationSnapshot base(ExecutionContext context) {
        LocationSnapshot location = context.get(ContextKeys.LOCATION);
        if (location != null) return location;
        UUID playerId = context.get(ContextKeys.PLAYER_ID);
        if (playerId == null) throw new IllegalStateException("Packet action requires a context location or actioner player");
        return context.waitSync(() -> {
            org.bukkit.entity.Player player = org.bukkit.Bukkit.getPlayer(playerId);
            if (player == null) throw new IllegalStateException("Actioner disconnected");
            return LocationSnapshot.from(player.getLocation());
        });
    }

}
