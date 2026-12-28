package me.blueslime.meteor.bukkit.packetevents.actions;

import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.data.*;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.color.Color;
import com.github.retrooper.packetevents.util.*;
import me.blueslime.meteor.minecraft.model.MinecraftLocation;
import java.util.*;

/** Explicit packet data factories for PacketEvents 2.12.0. No untyped/raw packet payload. */
final class PacketParticles {
    static final Set<String> DATA_FREE = Set.of(
        "AMBIENT_ENTITY_EFFECT",
        "ANGRY_VILLAGER",
        "BARRIER",
        "LIGHT",
        "BUBBLE",
        "CLOUD",
        "CRIT",
        "DAMAGE_INDICATOR",
        "DRIPPING_LAVA",
        "FALLING_LAVA",
        "LANDING_LAVA",
        "DRIPPING_WATER",
        "FALLING_WATER",
        "ELDER_GUARDIAN",
        "ENCHANTED_HIT",
        "ENCHANT",
        "END_ROD",
        "EXPLOSION_EMITTER",
        "EXPLOSION",
        "SONIC_BOOM",
        "FIREWORK",
        "FISHING",
        "FLAME",
        "SCULK_SOUL",
        "SCULK_CHARGE_POP",
        "SOUL_FIRE_FLAME",
        "SOUL",
        "HAPPY_VILLAGER",
        "COMPOSTER",
        "HEART",
        "ITEM_SLIME",
        "ITEM_SNOWBALL",
        "LARGE_SMOKE",
        "LAVA",
        "MYCELIUM",
        "NOTE",
        "POOF",
        "PORTAL",
        "RAIN",
        "SMOKE",
        "SNEEZE",
        "SPIT",
        "SQUID_INK",
        "SWEEP_ATTACK",
        "TOTEM_OF_UNDYING",
        "UNDERWATER",
        "SPLASH",
        "WITCH",
        "BUBBLE_POP",
        "CURRENT_DOWN",
        "BUBBLE_COLUMN_UP",
        "NAUTILUS",
        "DOLPHIN",
        "CAMPFIRE_COSY_SMOKE",
        "CAMPFIRE_SIGNAL_SMOKE",
        "DRIPPING_HONEY",
        "FALLING_HONEY",
        "LANDING_HONEY",
        "FALLING_NECTAR",
        "FALLING_SPORE_BLOSSOM",
        "ASH",
        "CRIMSON_SPORE",
        "WARPED_SPORE",
        "SPORE_BLOSSOM_AIR",
        "DRIPPING_OBSIDIAN_TEAR",
        "FALLING_OBSIDIAN_TEAR",
        "LANDING_OBSIDIAN_TEAR",
        "REVERSE_PORTAL",
        "WHITE_ASH",
        "SMALL_FLAME",
        "SNOWFLAKE",
        "DRIPPING_DRIPSTONE_LAVA",
        "FALLING_DRIPSTONE_LAVA",
        "DRIPPING_DRIPSTONE_WATER",
        "FALLING_DRIPSTONE_WATER",
        "GLOW_SQUID_INK",
        "GLOW",
        "WAX_ON",
        "WAX_OFF",
        "ELECTRIC_SPARK",
        "SCRAPE",
        "DRIPPING_CHERRY_LEAVES",
        "FALLING_CHERRY_LEAVES",
        "LANDING_CHERRY_LEAVES",
        "CHERRY_LEAVES",
        "EGG_CRACK",
        "GUST",
        "GUST_EMITTER",
        "WHITE_SMOKE",
        "DUST_PLUME",
        "GUST_DUST",
        "TRIAL_SPAWNER_DETECTION",
        "SMALL_GUST",
        "GUST_EMITTER_LARGE",
        "GUST_EMITTER_SMALL",
        "INFESTED",
        "ITEM_COBWEB",
        "TRIAL_SPAWNER_DETECTION_OMINOUS",
        "VAULT_CONNECTION",
        "OMINOUS_SPAWNING",
        "RAID_OMEN",
        "TRIAL_OMEN",
        "PALE_OAK_LEAVES",
        "FIREFLY",
        "COPPER_FIRE_FLAME",
        "PAUSE_MOB_GROWTH",
        "RESET_MOB_GROWTH"
    );
    static final Set<String> TYPED = Set.of(
        "DUST",
        "DUST_COLOR_TRANSITION",
        "BLOCK",
        "BLOCK_MARKER",
        "FALLING_DUST",
        "DUST_PILLAR",
        "BLOCK_CRUMBLE",
        "ITEM",
        "VIBRATION",
        "TRAIL",
        "SCULK_CHARGE",
        "SHRIEK",
        "ENTITY_EFFECT",
        "FLASH",
        "TINTED_LEAVES",
        "EFFECT",
        "INSTANT_EFFECT",
        "DRAGON_BREATH"
    );

    static String name(String input) {
        String key = input.strip().toUpperCase(Locale.ROOT).replace('-', '_');
        if (key.startsWith("MINECRAFT:")) {
            key = key.substring(10);
        }
        if (key.equals("REDSTONE")) {
            key = "DUST";
        }
        if (!DATA_FREE.contains(key) && !TYPED.contains(key)) {
            throw new IllegalArgumentException("Unsupported particle " + input);
        }
        return key;
    }

    record Data(
        String type,
        String block,
        String item,
        int red,
        int green,
        int blue,
        int alpha,
        int toRed,
        int toGreen,
        int toBlue,
        float size,
        float roll,
        float power,
        int ticks,
        double targetX,
        double targetY,
        double targetZ
    ) {
        Data {
            type = name(type);
            Objects.requireNonNull(block);
            Objects.requireNonNull(item);
            for (int channel : new int[] { red, green, blue, alpha, toRed, toGreen, toBlue }) {
                if (channel < 0 || channel > 255) {
                    throw new IllegalArgumentException("RGB channel bound");
                }
            }
            if (!finite(size, 0.01, 4)
                || !finite(roll, -Math.PI * 2, Math.PI * 2)
                || !finite(power, 0, 16)
                || ticks < 0
                || ticks > 1200
                || !finite(targetX, -1024, 1024)
                || !finite(targetY, -1024, 1024)
                || !finite(targetZ, -1024, 1024)) {
                throw new IllegalArgumentException("Packet particle payload bounds");
            }
            if (Set.of("BLOCK", "BLOCK_MARKER", "FALLING_DUST", "DUST_PILLAR", "BLOCK_CRUMBLE")
                .contains(type)
                && block.isBlank()) {
                throw new IllegalArgumentException("Particle requires block state");
            }
            if (type.equals("ITEM") && item.isBlank()) {
                throw new IllegalArgumentException("ITEM particle requires material");
            }
        }

        Particle<?> create(ParticleGeometry.Point point) {
            var color = new Color(red, green, blue);
            var to = new Color(toRed, toGreen, toBlue);
            return switch (type) {
            case "DUST" ->
                new Particle<>(ParticleTypes.DUST, new ParticleDustData(size, color));
            case "DUST_COLOR_TRANSITION" ->
                new Particle<>(
                    ParticleTypes.DUST_COLOR_TRANSITION,
                    new ParticleDustColorTransitionData(size, color, to)
                );
            case "BLOCK" -> new Particle<>(ParticleTypes.BLOCK, blockData());
            case "BLOCK_MARKER" -> new Particle<>(ParticleTypes.BLOCK_MARKER, blockData());
            case "FALLING_DUST" -> new Particle<>(ParticleTypes.FALLING_DUST, blockData());
            case "DUST_PILLAR" -> new Particle<>(ParticleTypes.DUST_PILLAR, blockData());
            case "BLOCK_CRUMBLE" -> new Particle<>(ParticleTypes.BLOCK_CRUMBLE, blockData());
            case "ITEM" ->
                new Particle<>(
                    ParticleTypes.ITEM,
                    new ParticleItemStackData(
                        ItemStack.builder()
                            .type(
                                Objects.requireNonNull(
                                    ItemTypes.getByName(
                                        normalize(item)
                                    ),
                                    "Unknown particle item"
                                )
                            )
                            .amount(1)
                            .build()
                    )
                );
            case "VIBRATION" ->
                new Particle<>(
                    ParticleTypes.VIBRATION,
                    new ParticleVibrationData(
                        PacketParticles.block(point.x(), point.y(), point.z()),
                        PacketParticles.block(
                            point.x() + targetX,
                            point.y() + targetY,
                            point.z() + targetZ
                        ),
                        ticks
                    )
                );
            case "TRAIL" ->
                new Particle<>(
                    ParticleTypes.TRAIL,
                    new ParticleTrailData(
                        new Vector3d(
                            point.x() + targetX,
                            point.y() + targetY,
                            point.z() + targetZ
                        ),
                        color,
                        ticks
                    )
                );
            case "SCULK_CHARGE" ->
                new Particle<>(
                    ParticleTypes.SCULK_CHARGE,
                    new ParticleSculkChargeData(roll)
                );
            case "SHRIEK" ->
                new Particle<>(ParticleTypes.SHRIEK, new ParticleShriekData(ticks));
            case "ENTITY_EFFECT" ->
                new Particle<>(
                    ParticleTypes.ENTITY_EFFECT,
                    new ParticleColorData(color.withAlpha(alpha))
                );
            case "FLASH" ->
                new Particle<>(
                    ParticleTypes.FLASH,
                    new ParticleColorData(color.withAlpha(alpha))
                );
            case "TINTED_LEAVES" ->
                new Particle<>(
                    ParticleTypes.TINTED_LEAVES,
                    new ParticleColorData(color.withAlpha(alpha))
                );
            case "EFFECT" ->
                new Particle<>(ParticleTypes.EFFECT, new ParticleSpellData(color, power));
            case "INSTANT_EFFECT" ->
                new Particle<>(
                    ParticleTypes.INSTANT_EFFECT,
                    new ParticleSpellData(color, power)
                );
            case "DRAGON_BREATH" ->
                new Particle<>(ParticleTypes.DRAGON_BREATH, new ParticlePowerData(power));
            default ->
                new Particle<>(
                    Objects.requireNonNull(
                        ParticleTypes.getByName(
                            "minecraft:" + type.toLowerCase(Locale.ROOT)
                        ),
                        "Particle unavailable for SDK"
                    )
                );
            };
        }

        private ParticleBlockStateData blockData() {
            return new ParticleBlockStateData(
                Objects.requireNonNull(
                    WrappedBlockState.getByString(
                        ClientVersion.V_1_21_11,
                        normalize(block)
                    ),
                    "Unknown block state"
                )
            );
        }
    }

    private static String normalize(String key) {
        key = key.strip().toLowerCase(Locale.ROOT);
        return key.contains(":") ? key : "minecraft:" + key;
    }

    private static Vector3i block(double x, double y, double z) {
        return new Vector3i((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
    }

    private static boolean finite(double n, double lo, double hi) {
        return Double.isFinite(n) && n >= lo && n <= hi;
    }
}
