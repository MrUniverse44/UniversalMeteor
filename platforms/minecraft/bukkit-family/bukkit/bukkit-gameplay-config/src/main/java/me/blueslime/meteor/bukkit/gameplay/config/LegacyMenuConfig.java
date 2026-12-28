package me.blueslime.meteor.bukkit.gameplay.config;

import me.blueslime.meteor.minecraft.items.api.ItemOptions;

import me.blueslime.meteor.minecraft.items.api.ItemDefinition;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.minecraft.ui.api.MenuDefinition;
import me.blueslime.meteor.configuration.yaml.YamlFormat;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.skins.api.SkinTexture;
import me.blueslime.meteor.minecraft.skins.codec.SkinPropertyCodec;
import me.blueslime.meteor.serialization.api.DataValue;
import org.bukkit.Material;
import me.blueslime.meteor.minecraft.ui.api.MenuClick;
import java.net.URI;
import java.util.*;
import java.util.function.*;

/**
 * Strict v3 MenuCompiler + ItemCompiler configuration subset. No Bukkit player/Inventory accesses.
 */
public final class LegacyMenuConfig {
    private final GameplayBindings bindings;
    private final Function<String, SkinTexture> cachedSkin;

    private record Placement(
        MenuDefinition.Button button,
        List<Integer> slots
    ) {}

    public LegacyMenuConfig(GameplayBindings bindings) {
        this(
            bindings,
            s -> {
                throw new IllegalArgumentException("Skin provider/cache required for " + s);
            }
        );
    }

    /**
     * Resolves only already cached skins. Implementation must never perform network I/O on native
     * lanes.
     */
    public LegacyMenuConfig(GameplayBindings bindings, Function<String, SkinTexture> cachedSkin) {
        this.bindings = Objects.requireNonNull(bindings);
        this.cachedSkin = Objects.requireNonNull(cachedSkin);
    }

    public MenuDefinition yaml(String menuId, String source) {
        return compile(menuId, new YamlFormat().decode(source));
    }

    public MenuDefinition compile(String menuId, DataValue tree) {
        var root = ConfigNode.of("$", tree);
        root.only("menu-settings", "items");
        var settings = root.child("menu-settings");
        settings.only(
            "size",
            "rows",
            "title",
            "name",
            "open",
            "close",
            "policy",
            "overwrite-listeners",
            "on-open",
            "on-denied-open",
            "on-close"
        );
        int size;
        if (settings.has("size")) {
            size = settings.integer("size", 54);
        } else {
            int rows = settings.integer("rows", 54);
            size = rows >= 1 && rows <= 6 ? rows * 9 : rows;
        }
        if (size < 9 || size > 54 || size % 9 != 0) {
            throw settings.fail("Menu size must be 9..54 and divisible by 9");
        }
        var open = settings.child("open");
        open.only("conditions", "condition-mode", "actions", "denied-actions");
        var close = settings.child("close");
        close.only("actions");
        var policy = settings.child("policy");
        policy.only("cancel-top-clicks", "cancel-player-inventory-clicks", "cancel-drag");
        boolean cancelDefault = !settings.bool("overwrite-listeners", false);
        if (!policy.bool("cancel-top-clicks", cancelDefault)) {
            throw policy.fail("Unrestricted top inventory mutations unsupported");
        }
        var menuPolicy = new MenuDefinition.Policy(
            !policy.bool("cancel-player-inventory-clicks", cancelDefault),
            !policy.bool("cancel-drag", cancelDefault)
        );
        var id = bindings.id(menuId);
        var slots = new LinkedHashMap<Integer, MenuDefinition.Button>();
        var flexible = new ArrayList<Placement>();
        var items = root.child("items");
        for (String itemId : items.keys()) {
            var item = items.child(itemId);
            Placement candidate;
            try {
                candidate = compileItem(id, itemId, item);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException(item.path() + ": " + e.getMessage(), e);
            }
            if (candidate.slots().isEmpty()) {
                flexible.add(candidate);
                continue;
            }
            for (int slot : candidate.slots()) {
                if (slot < 0
                    || slot >= size
                    || slots.putIfAbsent(slot, candidate.button()) != null) {
                    throw item.fail("Invalid or duplicate slot " + slot);
                }
            }
        }
        for (var candidate : flexible) {
            int slot = 0;
            while (slot < size && slots.containsKey(slot)) {
                slot++;
            }
            if (slot == size) {
                throw items.fail("No room for first-empty placement");
            }
            slots.put(slot, candidate.button());
        }
        var allowed = bindings.conditions(open.strings("conditions"), open.text("condition-mode", "all"));
        return new MenuDefinition(
            id,
            size / 9,
            bindings.text(settings.text("title", settings.text("name", menuId))),
            slots,
            allowed,
            bindings.plan(preferred(open, "actions", settings, "on-open")),
            bindings.plan(preferred(open, "denied-actions", settings, "on-denied-open")),
            bindings.plan(preferred(close, "actions", settings, "on-close")),
            menuPolicy
        );
    }

    private static List<String> preferred(
        ConfigNode primary,
        String key,
        ConfigNode secondary,
        String fallback
    ) {
        var value = primary.strings(key);
        return value.isEmpty() ? secondary.strings(fallback) : value;
    }

    private Placement compileItem(NamespacedKey menu, String itemId, ConfigNode item) {
        item.only(
            "material",
            "name",
            "lore",
            "amount",
            "skin",
            "damage",
            "unbreakable",
            "custom-model-data",
            "item-flags",
            "enchantments",
            "stored-enchantments",
            "slot",
            "slots",
            "placement",
            "auto-equip",
            "actions",
            "denied-actions",
            "conditions",
            "conditions-mode",
            "visibility",
            "interactions",
            "render-policy",
            "armor-color",
            "armor-trim",
            "potion-type",
            "potion-color",
            "ominous-level",
            "banner-patterns",
            "book",
            "spawn-egg-type",
            "music-instrument",
            "policy",
            "allow-item-move",
            "allow-item-drop",
            "allow-item-drag"
        );
        if (item.bool("auto-equip", false)) {
            throw item.fail("Armor auto-equip not valid inside menus");
        }
        String render = item.text("render-policy", "auto");
        if (!Set.of("auto", "automatic", "dynamic", "runtime")
            .contains(render.toLowerCase(Locale.ROOT))) {
            throw item.fail("Only auto/dynamic rendering is supported");
        }
        var protection = item.child("policy");
        protection.only(
            "allow-move",
            "allow-drop",
            "allow-drag",
            "allow-world-interaction",
            "cancel-unhandled-interactions"
        );
        if (protection.bool("allow-move", item.bool("allow-item-move", false))
            || protection.bool("allow-drop", item.bool("allow-item-drop", false))
            || protection.bool("allow-drag", item.bool("allow-item-drag", false))
            || protection.bool("allow-world-interaction", false)
            || !protection.bool("cancel-unhandled-interactions", true)) {
            throw protection.fail("Unsafe or unhandled menu ownership policy unsupported");
        }
        String material = item.text("material", "POTION");
        String skin = item.text("skin", "");
        if (material.startsWith("texture:") || material.startsWith("player:")) {
            if (skin.isEmpty()) {
                skin = material;
            }
            material = "PLAYER_HEAD";
        }
        Optional<SkinTexture> texture = skin.isEmpty() ? Optional.empty() : Optional.of(resolveSkin(skin));
        var nativeMaterial = Material.matchMaterial(material);
        int amount = item.integer("amount", 1);
        if (nativeMaterial == null
            || Set.of(Material.AIR, Material.CAVE_AIR, Material.VOID_AIR)
                .contains(nativeMaterial)
            || amount < 1
            || amount > 99) {
            throw item.fail("Invalid material or amount " + material);
        }
        if (texture.isPresent() && nativeMaterial != Material.PLAYER_HEAD) {
            throw item.fail("Skin requires PLAYER_HEAD");
        }
        var metadata = ItemOptions.builder().unsafeEnchantments(true);
        if (item.has("damage")) {
            metadata.damage(item.integer("damage", 0));
        }
        for (var flag : item.strings("item-flags")) {
            metadata.flag(flag.toUpperCase(Locale.ROOT));
        }
        enchantments(item.strings("enchantments"), metadata::enchant);
        enchantments(item.strings("stored-enchantments"), metadata::storedEnchant);
        if (item.has("armor-color")) {
            metadata.leatherColor(rgb(item.text("armor-color", "")));
        }
        if (item.has("armor-trim")) {
            var trim = item.child("armor-trim");
            trim.only("material", "pattern");
            if (!trim.has("material")) {
                throw trim.fail("armor-trim.material required");
            }
            metadata.trim(
                new ItemOptions.Trim(
                    registry(trim.text("material", "diamond")),
                    registry(trim.text("pattern", "coast"))
                )
            );
        }
        if (item.has("potion-type") || item.has("potion-color")) {
            metadata.potion(
                new ItemOptions.Potion(
                    item.has("potion-type")
                        ? Optional.of(registry(item.text("potion-type", "")))
                        : Optional.empty(),
                    List.of(),
                    item.has("potion-color")
                        ? OptionalInt.of(rgb(item.text("potion-color", "")))
                        : OptionalInt.empty()
                )
            );
        }
        if (item.has("ominous-level")) {
            metadata.ominousLevel(item.integer("ominous-level", 1));
        }
        if (item.has("banner-patterns")) {
            metadata.banner(
                item.strings("banner-patterns").stream()
                    .map(
                        line -> {
                            var split = line.split(",", -1);
                            if (split.length != 2) {
                                throw item.fail("Banner pattern format color,pattern");
                            }
                            return new ItemOptions.Banner(
                                split[0].strip().toUpperCase(Locale.ROOT),
                                registry(split[1])
                            );
                        }
                    )
                    .toList()
            );
        }
        if (item.has("book")) {
            var book = item.child("book");
            book.only("title", "author", "pages");
            metadata.book(
                new ItemOptions.Book(
                    book.has("title")
                        ? Optional.of(bindings.text(book.text("title", "")))
                        : Optional.empty(),
                    book.has("author")
                        ? Optional.of(bindings.text(book.text("author", "")))
                        : Optional.empty(),
                    book.strings("pages").stream().map(bindings::text).toList()
                )
            );
        }
        if (item.has("spawn-egg-type")) {
            metadata.spawnEgg(registry(item.text("spawn-egg-type", "")));
        }
        if (item.has("music-instrument")) {
            metadata.instrument(registry(item.text("music-instrument", "")));
        }
        var id = NamespacedKey.parse(
            menu.namespace()
                + ":"
                + menu.path()
                + "/"
                + itemId.toLowerCase(Locale.ROOT)
        );
        var definition = new ItemDefinition(
            id,
            material,
            amount,
            bindings.text(item.text("name", "")),
            item.strings("lore").stream().map(bindings::text).toList(),
            item.bool("unbreakable", false),
            item.has("custom-model-data")
                ? Optional.of(item.integer("custom-model-data", 0))
                : Optional.empty(),
            texture,
            metadata.build()
        );
        var visibility = item.child("visibility");
        visibility.only("conditions", "mode");
        var visible = visibility.has("conditions")
            ? bindings.conditions(
                visibility.strings("conditions"),
                visibility.text("mode", "all")
            )
            : bindings.conditions(
                item.strings("conditions"),
                item.text("conditions-mode", "all")
            );
        Optional<MenuDefinition.Interaction> fallback = Optional.empty();
        var interactions = new EnumMap<MenuClick, MenuDefinition.Interaction>(MenuClick.class);
        if (item.has("actions") || item.has("denied-actions")) {
            fallback = Optional.of(
                new MenuDefinition.Interaction(
                    c -> true,
                    bindings.plan(item.strings("actions")),
                    bindings.plan(item.strings("denied-actions"))
                )
            );
        }
        var explicit = item.child("interactions");
        boolean explicitFallback = false;
        for (String key : explicit.keys()) {
            var n = explicit.child(key);
            n.only(
                "conditions",
                "condition-mode",
                "mode",
                "actions",
                "denied-actions",
                "on-denied"
            );
            var c = bindings.conditions(
                n.strings("conditions"),
                n.text("condition-mode", n.text("mode", "all"))
            );
            var rule = new MenuDefinition.Interaction(
                c,
                bindings.plan(n.strings("actions")),
                bindings.plan(
                    n.has("denied-actions")
                        ? n.strings("denied-actions")
                        : n.strings("on-denied")
                )
            );
            if (Set.of("any", "all", "click", "default").contains(key.toLowerCase(Locale.ROOT))) {
                if (explicitFallback) {
                    throw n.fail("Duplicate default interaction");
                }
                fallback = Optional.of(rule);
                explicitFallback = true;
            } else if (interactions.putIfAbsent(click(key), rule) != null) {
                throw n.fail("Duplicate interaction");
            }
        }
        var placement = item.child("placement");
        placement.only("type", "slot", "slots");
        List<Integer> slots;
        if (placement.has("type")) {
            String type = placement.text("type", "").toLowerCase(Locale.ROOT);
            slots = switch (type) {
            case "slot", "slots" -> {
                var positions = positions(placement);
                if (positions.isEmpty()) {
                    throw placement.fail("Slot placement requires slots or slot");
                }
                yield positions;
            }
            case "first-empty", "firstempty", "empty", "automatic", "default" ->
                List.of();
            case "auto" -> positions(placement);
            default -> throw placement.fail("Unsupported menu placement " + type);
            };
        } else {
            if (!placement.keys().isEmpty()) {
                throw placement.fail("Explicit placement requires type");
            }
            slots = positions(item);
        }
        return new Placement(
            new MenuDefinition.Button(definition, visible, interactions, fallback),
            slots
        );
    }

    private static List<Integer> positions(ConfigNode n) {
        var list = n.integers("slots");
        return !list.isEmpty() ? list : n.has("slot") ? List.of(n.integer("slot", 0)) : List.of();
    }

    private static MenuClick click(String key) {
        return switch (key.toLowerCase(Locale.ROOT).replace('_', '-')) {
        case "left", "left-click", "leftclick" -> MenuClick.LEFT;
        case "right", "right-click", "rightclick" -> MenuClick.RIGHT;
        case "shift-left", "shift-left-click", "shiftleft", "shiftleftclick" ->
            MenuClick.SHIFT_LEFT;
        case "shift-right", "shift-right-click", "shiftright", "shiftrightclick" ->
            MenuClick.SHIFT_RIGHT;
        case "middle", "middle-click", "middleclick" -> MenuClick.MIDDLE;
        case "double", "double-click", "doubleclick" -> MenuClick.DOUBLE_CLICK;
        case "number", "number-key", "numberkey", "hotbar" -> MenuClick.NUMBER_KEY;
        case "drop", "q" -> MenuClick.DROP;
        case "control-drop", "ctrl-drop", "controldrop", "ctrldrop" -> MenuClick.CONTROL_DROP;
        case "swap-offhand", "swap-off-hand", "swapoffhand", "offhand-swap" ->
            MenuClick.SWAP_OFFHAND;
        case "creative", "creative-click" -> MenuClick.CREATIVE;
        case "unknown" -> MenuClick.UNKNOWN;
        default -> throw new IllegalArgumentException("Unsupported inventory click " + key);
        };
    }

    private static NamespacedKey registry(String value) {
        String key = value.strip().toLowerCase(Locale.ROOT);
        return NamespacedKey.parse(key.contains(":") ? key : "minecraft:" + key);
    }

    private static void enchantments(
        List<String> values,
        BiConsumer<NamespacedKey, Integer> target
    ) {
        var keys = new HashSet<NamespacedKey>();
        for (String value : values) {
            var parts = value.strip().split(",", -1);
            if (parts.length > 2) {
                throw new IllegalArgumentException("Enchantment format name,level");
            }
            var id = registry(parts[0]);
            if (!keys.add(id)) {
                throw new IllegalArgumentException("Duplicate enchantment " + id);
            }
            target.accept(id, parts.length == 1 ? 1 : Integer.parseInt(parts[1].strip()));
        }
    }

    private static int rgb(String raw) {
        String value = raw.strip();
        if (value.matches("#[0-9a-fA-F]{6}")) {
            return Integer.parseInt(value.substring(1), 16);
        }
        String[] pieces = value.split(",", -1);
        if (pieces.length == 3) {
            int result = 0;
            for (var piece : pieces) {
                int component = Integer.parseInt(piece.strip());
                if (component < 0 || component > 255) {
                    throw new IllegalArgumentException("RGB component outside 0..255");
                }
                result = (result << 8) | component;
            }
            return result;
        }
        return switch (value.toLowerCase(Locale.ROOT)) {
        case "black" -> 0x000000;
        case "white" -> 0xffffff;
        case "red" -> 0xff0000;
        case "green" -> 0x008000;
        case "blue" -> 0x0000ff;
        case "yellow" -> 0xffff00;
        case "orange" -> 0xffa500;
        case "purple" -> 0x800080;
        default -> throw new IllegalArgumentException("Unsupported color " + value);
        };
    }

    private SkinTexture resolveSkin(String value) {
        if (value.startsWith("hash:")) {
            return SkinTexture.ofHash(value.substring(5));
        }
        if (value.matches("[a-fA-F0-9]{32,128}")) {
            return SkinTexture.ofHash(value);
        }
        if (value.startsWith("http://") || value.startsWith("https://")) {
            return new SkinTexture(URI.create(value), Optional.empty());
        }
        if (value.startsWith("texture:") || value.startsWith("base64:")) {
            return SkinPropertyCodec.decode(
                new SkinTexture.Property(
                    value.substring(value.indexOf(':') + 1),
                    Optional.empty()
                )
            );
        }
        return Objects.requireNonNull(cachedSkin.apply(value), "Missing cached skin");
    }
}
