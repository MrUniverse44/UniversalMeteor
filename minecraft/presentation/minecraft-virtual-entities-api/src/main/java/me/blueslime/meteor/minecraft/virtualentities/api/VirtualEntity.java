package me.blueslime.meteor.minecraft.virtualentities.api;

import me.blueslime.meteor.minecraft.model.MinecraftLocation;
import me.blueslime.meteor.minecraft.skins.api.SkinTexture;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.text.api.Text;
import java.util.*;

/** Detached viewer-private visual definition. Transport, not native server entity ownership. */
public record VirtualEntity(
    UUID id,
    Kind kind,
    MinecraftLocation location,
    boolean invisible,
    boolean glowing,
    Optional<Text> name,
    boolean nameVisible,
    Appearance appearance
) {
    public enum Kind {
        ARMOR_STAND,
        TEXT_DISPLAY,
        INTERACTION,
        ITEM_DISPLAY,
        BLOCK_DISPLAY
    }

    public enum Equipment {
        MAIN_HAND,
        OFF_HAND,
        BOOTS,
        LEGGINGS,
        CHEST_PLATE
    }

    public record Hitbox(
        float width,
        float height,
        boolean response
    ) {
        public Hitbox {
            if (!Float.isFinite(width)
                || !Float.isFinite(height)
                || width <= 0
                || width > 16
                || height <= 0
                || height > 16) {
                throw new IllegalArgumentException("Hitbox bounds");
            }
        }

        public static Hitbox defaults() {
            return new Hitbox(1, 1, false);
        }
    }

    public record Vec(
        float x,
        float y,
        float z
    ) {
        public Vec {
            if (!Float.isFinite(x)
                || !Float.isFinite(y)
                || !Float.isFinite(z)
                || Math.abs(x) > 64
                || Math.abs(y) > 64
                || Math.abs(z) > 64) {
                throw new IllegalArgumentException("Display transform vector bounds");
            }
        }
    }

    public record Rotation(
        float x,
        float y,
        float z,
        float w
    ) {
        public Rotation {
            double norm = Math.sqrt((double) x * x + (double) y * y + (double) z * z + (double) w * w);
            if (!Double.isFinite(norm) || norm < 1e-8) {
                throw new IllegalArgumentException("Invalid display quaternion");
            }
            x /= norm;
            y /= norm;
            z /= norm;
            w /= norm;
        }

        public static Rotation identity() {
            return new Rotation(0, 0, 0, 1);
        }
    }

    public record Transform(
        Vec translation,
        Vec scale,
        Rotation left,
        Rotation right,
        int delay,
        int duration,
        int teleportDuration
    ) {
        public Transform {
            Objects.requireNonNull(translation);
            Objects.requireNonNull(scale);
            Objects.requireNonNull(left);
            Objects.requireNonNull(right);
            if (scale.x() <= 0
                || scale.y() <= 0
                || scale.z() <= 0
                || scale.x() > 16
                || scale.y() > 16
                || scale.z() > 16
                || delay < 0
                || delay > 1200
                || duration < 0
                || duration > 1200
                || teleportDuration < 0
                || teleportDuration > 59) {
                throw new IllegalArgumentException("Display transform bounds");
            }
        }
    }

    public record Appearance(
        boolean silent,
        boolean noGravity,
        double scale,
        Optional<NamespacedKey> item,
        Optional<NamespacedKey> block,
        Optional<NamespacedKey> helmet,
        Optional<SkinTexture> skin,
        Map<Equipment, NamespacedKey> equipment,
        Hitbox hitbox,
        Optional<Transform> transform
    ) {
        public Appearance {
            Objects.requireNonNull(item);
            Objects.requireNonNull(block);
            Objects.requireNonNull(helmet);
            Objects.requireNonNull(skin);
            equipment = Map.copyOf(equipment);
            Objects.requireNonNull(hitbox);
            Objects.requireNonNull(transform);
            if (skin.isPresent()
                && !helmet.or(() -> item)
                    .filter(k -> k.toString().equals("minecraft:player_head"))
                    .isPresent()) {
                throw new IllegalArgumentException("Skin requires player-head content");
            }
            if (!Double.isFinite(scale) || scale < 0.0625 || scale > 16) {
                throw new IllegalArgumentException("Scale outside 0.0625..16");
            }
        }

        public Appearance(
            boolean silent,
            boolean noGravity,
            double scale,
            Optional<NamespacedKey> item,
            Optional<NamespacedKey> block,
            Optional<NamespacedKey> helmet,
            Optional<SkinTexture> skin
        ) {
            this(
                silent,
                noGravity,
                scale,
                item,
                block,
                helmet,
                skin,
                Map.of(),
                Hitbox.defaults(),
                Optional.empty()
            );
        }

        public Appearance(
            boolean silent,
            boolean noGravity,
            double scale,
            Optional<NamespacedKey> item,
            Optional<NamespacedKey> block,
            Optional<NamespacedKey> helmet
        ) {
            this(silent, noGravity, scale, item, block, helmet, Optional.empty());
        }

        public static Appearance defaults() {
            return new Appearance(
                false,
                true,
                1,
                Optional.empty(),
                Optional.empty(),
                Optional.empty()
            );
        }
    }

    public VirtualEntity(
        UUID id,
        Kind kind,
        MinecraftLocation location,
        boolean invisible,
        boolean glowing,
        Optional<Text> name,
        boolean nameVisible
    ) {
        this(id, kind, location, invisible, glowing, name, nameVisible, Appearance.defaults());
    }

    public VirtualEntity {
        Objects.requireNonNull(id);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(location);
        Objects.requireNonNull(name);
        Objects.requireNonNull(appearance);
        if (kind == Kind.TEXT_DISPLAY && name.isEmpty()) {
            throw new IllegalArgumentException("Text display requires text");
        }
        if ((kind == Kind.ITEM_DISPLAY) != appearance.item().isPresent()
            || (kind == Kind.BLOCK_DISPLAY) != appearance.block().isPresent()
            || (kind != Kind.ARMOR_STAND && appearance.helmet().isPresent())) {
            throw new IllegalArgumentException("Content does not match virtual entity kind");
        }
        if (kind != Kind.ARMOR_STAND && !appearance.equipment().isEmpty()) {
            throw new IllegalArgumentException("Equipment requires armor stand");
        }
        if (kind != Kind.INTERACTION && !appearance.hitbox().equals(Hitbox.defaults())) {
            throw new IllegalArgumentException("Hitbox requires interaction");
        }
        if (appearance.transform().isPresent()
            && kind != Kind.TEXT_DISPLAY
            && kind != Kind.ITEM_DISPLAY
            && kind != Kind.BLOCK_DISPLAY) {
            throw new IllegalArgumentException("Transform requires display");
        }
        if (kind == Kind.INTERACTION && appearance.scale() != 1) {
            throw new IllegalArgumentException("Interaction scale is not supported");
        }
    }
}
