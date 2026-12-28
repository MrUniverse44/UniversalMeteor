package me.blueslime.meteor.bukkit.items;

import me.blueslime.meteor.minecraft.items.api.ItemOptions;

import me.blueslime.meteor.minecraft.items.api.ItemDefinition;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.bukkit.skins.BukkitSkins;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.text.legacy.LegacyText;
import org.bukkit.Material;
import org.bukkit.Registry;
import org.bukkit.Keyed;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.meta.*;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.block.banner.Pattern;
import org.bukkit.potion.PotionEffect;
import me.blueslime.meteor.serialization.api.DataValue;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import java.util.*;

/**
 * Creates fresh native stacks on the owning lane. Managed identity exists only in the plugin PDC
 * namespace.
 */
public final class BukkitItems {
    public record Identity(
        NamespacedKey item,
        UUID session
    ) {}

    private final org.bukkit.NamespacedKey idKey, sessionKey;
    private final Plugin plugin;
    private final LegacyText text = new LegacyText(true);

    public BukkitItems(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin);
        idKey = new org.bukkit.NamespacedKey(plugin, "meteor_item");
        sessionKey = new org.bukkit.NamespacedKey(plugin, "meteor_item_session");
    }

    public ItemStack render(ItemDefinition definition, ActionContext context, UUID session) {
        var material = Material.matchMaterial(definition.material());
        if (material == null
            || !material.isItem()
            || material.isAir()
            || definition.amount() > material.getMaxStackSize()) {
            throw new IllegalArgumentException(
                "Invalid material or amount: " + definition.material()
            );
        }
        var stack = new ItemStack(material, definition.amount());
        var meta = stack.getItemMeta();
        if (meta == null) {
            throw new IllegalArgumentException("Item has no metadata");
        }
        meta.setDisplayName(text.render(definition.name().apply(context)));
        meta.setLore(definition.lore().stream().map(f -> text.render(f.apply(context))).toList());
        meta.setUnbreakable(definition.unbreakable());
        definition.customModelData().ifPresent(meta::setCustomModelData);
        definition
            .skin()
            .ifPresent(
                s -> {
                    if (!(meta instanceof SkullMeta skull)) {
                        throw new IllegalArgumentException("Texture requires player head");
                    }
                    BukkitSkins.apply(skull, s);
                }
            );
        applyOptions(stack, meta, definition.options(), context);
        var pdc = meta.getPersistentDataContainer();
        pdc.set(idKey, PersistentDataType.STRING, definition.id().toString());
        pdc.set(sessionKey, PersistentDataType.STRING, session.toString());
        stack.setItemMeta(meta);
        return stack;
    }

    private static <T extends Keyed> T registry(Registry<T> registry, NamespacedKey key) {
        return Optional.ofNullable(
            registry.get(org.bukkit.NamespacedKey.fromString(key.toString()))
        )
            .orElseThrow(
                () -> new IllegalArgumentException("Unknown native registry key " + key)
            );
    }

    private static <T> T require(ItemMeta meta, Class<T> type) {
        if (!type.isInstance(meta)) {
            throw new IllegalArgumentException("Metadata requires " + type.getSimpleName());
        }
        return type.cast(meta);
    }

    private String rendered(
        java.util.function.Function<ActionContext, me.blueslime.meteor.text.api.Text> template,
        ActionContext ctx,
        int max
    ) {
        var result = text.render(template.apply(ctx));
        if (result.length() > max) {
            throw new IllegalArgumentException("Item text exceeds native bound");
        }
        return result;
    }

    private void applyOptions(
        ItemStack stack,
        ItemMeta meta,
        ItemOptions options,
        ActionContext ctx
    ) {
        options.damage()
            .ifPresent(
                v -> {
                    var d = require(meta, Damageable.class);
                    int max = stack.getType().getMaxDurability();
                    if (max > 0 && v >= max) {
                        throw new IllegalArgumentException(
                            "Damage exceeds material durability"
                        );
                    }
                    d.setDamage(v);
                }
            );
        options.enchantments()
            .forEach(
                (id, level) -> {
                    var enchant = registry(Registry.ENCHANTMENT, id);
                    if (!options.unsafeEnchantments()
                        && (!enchant.canEnchantItem(stack)
                            || meta.hasConflictingEnchant(enchant))) {
                        throw new IllegalArgumentException(
                            "Incompatible enchantment " + id
                        );
                    }
                    if (!meta.addEnchant(enchant, level, options.unsafeEnchantments())) {
                        throw new IllegalArgumentException("Enchantment rejected " + id);
                    }
                }
            );
        if (!options.storedEnchantments().isEmpty()) {
            var stored = require(meta, EnchantmentStorageMeta.class);
            options.storedEnchantments()
                .forEach(
                    (id, level) -> {
                        if (!stored.addStoredEnchant(
                            registry(Registry.ENCHANTMENT, id),
                            level,
                            options.unsafeEnchantments()
                        )) {
                            throw new IllegalArgumentException(
                                "Stored enchantment rejected " + id
                            );
                        }
                    }
                );
        }
        if (!options.flags().isEmpty()) {
            meta.addItemFlags(
                options.flags().stream().map(ItemFlag::valueOf).toArray(ItemFlag[]::new)
            );
        }
        options.book()
            .ifPresent(
                book -> {
                    var writable = require(meta, WritableBookMeta.class);
                    if (book.title().isPresent() || book.author().isPresent()) {
                        var written = require(meta, BookMeta.class);
                        book.title()
                            .ifPresent(
                                t -> {
                                    if (!written.setTitle(rendered(t, ctx, 32))) {
                                        throw new IllegalArgumentException(
                                            "Book title rejected"
                                        );
                                    }
                                }
                            );
                        book.author()
                            .ifPresent(a -> written.setAuthor(rendered(a, ctx, 64)));
                    }
                    writable.setPages(
                        book.pages().stream()
                            .map(t -> rendered(t, ctx, 8192))
                            .toList()
                    );
                }
            );
        options.potion()
            .ifPresent(
                p -> {
                    var nativePotion = require(meta, PotionMeta.class);
                    p.base()
                        .ifPresent(
                            v -> nativePotion.setBasePotionType(
                                registry(Registry.POTION, v)
                            )
                        );
                    for (var fx : p.effects()) {
                        nativePotion.addCustomEffect(
                            new PotionEffect(
                                registry(Registry.EFFECT, fx.type()),
                                fx.ticks(),
                                fx.amplifier(),
                                fx.ambient(),
                                fx.particles(),
                                fx.icon()
                            ),
                            true
                        );
                    }
                    p.color().ifPresent(c -> nativePotion.setColor(Color.fromRGB(c)));
                }
            );
        if (!options.banner().isEmpty()) {
            require(meta, BannerMeta.class)
                .setPatterns(
                    options.banner().stream()
                        .map(
                            b -> new Pattern(
                                DyeColor.valueOf(b.color()),
                                registry(
                                    Registry.BANNER_PATTERN,
                                    b.pattern()
                                )
                            )
                        )
                        .toList()
                );
        }
        options.trim()
            .ifPresent(
                t -> require(meta, ArmorMeta.class)
                    .setTrim(
                        new ArmorTrim(
                            registry(
                                Registry.TRIM_MATERIAL,
                                t.material()
                            ),
                            registry(
                                Registry.TRIM_PATTERN,
                                t.pattern()
                            )
                        )
                    )
            );
        options.leatherColor()
            .ifPresent(c -> require(meta, LeatherArmorMeta.class).setColor(Color.fromRGB(c)));
        options.instrument()
            .ifPresent(
                i -> require(meta, MusicInstrumentMeta.class)
                    .setInstrument(registry(Registry.INSTRUMENT, i))
            );
        options.ominousLevel()
            .ifPresent(i -> require(meta, OminousBottleMeta.class).setAmplifier(i));
        options.spawnEgg()
            .ifPresent(
                i -> require(meta, SpawnEggMeta.class)
                    .setSpawnedType(registry(Registry.ENTITY_TYPE, i))
            );
        if (!options.chargedProjectiles().isEmpty()) {
            require(meta, CrossbowMeta.class)
                .setChargedProjectiles(
                    options.chargedProjectiles().stream()
                        .map(m -> new ItemStack(Material.valueOf(m)))
                        .toList()
                );
        }
        options.persistentData()
            .forEach(
                (name, value) -> {
                    var key = new org.bukkit.NamespacedKey(plugin, name);
                    var pdc = meta.getPersistentDataContainer();
                    switch (value) {
                    case DataValue.StringValue v ->
                        pdc.set(key, PersistentDataType.STRING, v.value());
                    case DataValue.BooleanValue v ->
                        pdc.set(
                            key,
                            PersistentDataType.BYTE,
                            (byte) (v.value() ? 1 : 0)
                        );
                    case DataValue.NumberValue v ->
                        pdc.set(
                            key,
                            PersistentDataType.LONG,
                            v.value().longValueExact()
                        );
                    default ->
                        throw new IllegalArgumentException(
                            "Unsupported persistent item data"
                        );
                    }
                }
            );
    }

    public Optional<Identity> identity(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        var pdc = stack.getItemMeta().getPersistentDataContainer();
        var id = pdc.get(idKey, PersistentDataType.STRING);
        var session = pdc.get(sessionKey, PersistentDataType.STRING);
        try {
            return id == null || session == null
                ? Optional.empty()
                : Optional.of(new Identity(NamespacedKey.parse(id), UUID.fromString(session)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
