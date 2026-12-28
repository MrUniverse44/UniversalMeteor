package me.blueslime.meteor.minecraft.model;

import java.util.Objects;

/** Immutable location snapshot. Never retains or resolves a native world handle. */
public record MinecraftLocation(
    WorldId world,
    double x,
    double y,
    double z,
    float yaw,
    float pitch
) {
    public MinecraftLocation {
        Objects.requireNonNull(world);
        if (!Double.isFinite(x)
            || !Double.isFinite(y)
            || !Double.isFinite(z)
            || !Float.isFinite(yaw)
            || !Float.isFinite(pitch)) {
            throw new IllegalArgumentException("Non-finite location");
        }
    }

    private static int block(double n) {
        double floor = Math.floor(n);
        if (floor < Integer.MIN_VALUE || floor > Integer.MAX_VALUE) {
            throw new ArithmeticException("Coordinate outside integer range");
        }
        return (int) floor;
    }

    public BlockPosition block() {
        return new BlockPosition(world, block(x), block(y), block(z));
    }
}
