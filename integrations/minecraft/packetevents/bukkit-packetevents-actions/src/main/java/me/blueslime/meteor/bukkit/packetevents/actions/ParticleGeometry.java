package me.blueslime.meteor.bukkit.packetevents.actions;

import me.blueslime.meteor.minecraft.model.MinecraftLocation;
import java.util.*;

/**
 * Bounded deterministic point enumeration. No native reads and no trigonometry after preparation.
 */
final class ParticleGeometry {
    enum Shape {
        POINT,
        LINE,
        RING,
        HELIX
    }

    record Point(
        double x,
        double y,
        double z
    ) {}

    static List<Point> points(
        Shape shape,
        MinecraftLocation center,
        int samples,
        double radius,
        double length,
        double height,
        double turns
    ) {
        if (samples < 1
            || samples > 128
            || !finite(radius, 0, 64)
            || !finite(length, 0, 64)
            || !finite(height, -64, 64)
            || !finite(turns, 0.1, 16)) {
            throw new IllegalArgumentException("Particle geometry bounds");
        }
        if (shape == Shape.POINT && samples != 1) {
            throw new IllegalArgumentException("POINT uses one sample");
        }
        var out = new ArrayList<Point>(samples);
        double heading = Math.toRadians(center.yaw());
        for (int i = 0; i < samples; i++) {
            double fraction = samples == 1 ? 0 : (double) i / (samples - 1), x = 0, y = 0, z = 0;
            switch (shape) {
            case POINT -> {
            }
            case LINE -> {
                x = -Math.sin(heading) * fraction * length;
                z = Math.cos(heading) * fraction * length;
                y = fraction * height;
            }
            case RING -> {
                double a = 2 * Math.PI * i / samples + heading;
                x = Math.cos(a) * radius;
                z = Math.sin(a) * radius;
            }
            case HELIX -> {
                double a = 2 * Math.PI * fraction * turns + heading;
                x = Math.cos(a) * radius;
                z = Math.sin(a) * radius;
                y = fraction * height;
            }
            }
            out.add(new Point(center.x() + x, center.y() + y, center.z() + z));
        }
        return List.copyOf(out);
    }

    private static boolean finite(double v, double min, double max) {
        return Double.isFinite(v) && v >= min && v <= max;
    }
}
