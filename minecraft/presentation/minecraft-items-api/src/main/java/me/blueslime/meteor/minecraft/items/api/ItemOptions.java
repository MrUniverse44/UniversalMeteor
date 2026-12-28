package me.blueslime.meteor.minecraft.items.api;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.text.api.Text;
import java.util.*;
import java.util.function.Function;

/**
 * Detached optional metadata for legacy ItemWrapper capabilities. No native stack, registry or
 * player references.
 */
public record ItemOptions(
    OptionalInt damage,
    Map<NamespacedKey, Integer> enchantments,
    Map<NamespacedKey, Integer> storedEnchantments,
    boolean unsafeEnchantments,
    Set<String> flags,
    Optional<Book> book,
    Optional<Potion> potion,
    List<Banner> banner,
    Optional<Trim> trim,
    OptionalInt leatherColor,
    Optional<NamespacedKey> instrument,
    OptionalInt ominousLevel,
    Optional<NamespacedKey> spawnEgg,
    List<String> chargedProjectiles,
    Map<String, DataValue> persistentData
) {
    public record Book(
        Optional<Function<ActionContext, Text>> title,
        Optional<Function<ActionContext, Text>> author,
        List<Function<ActionContext, Text>> pages
    ) {
        public Book {
            Objects.requireNonNull(title);
            Objects.requireNonNull(author);
            pages = List.copyOf(pages);
            if (pages.size() > 100) {
                throw new IllegalArgumentException("Book page limit");
            }
        }
    }

    public record Effect(
        NamespacedKey type,
        int ticks,
        int amplifier,
        boolean ambient,
        boolean particles,
        boolean icon
    ) {
        public Effect {
            Objects.requireNonNull(type);
            if (ticks < 1 || ticks > 120000 || amplifier < 0 || amplifier > 255) {
                throw new IllegalArgumentException("Potion effect bounds");
            }
        }
    }

    public record Potion(
        Optional<NamespacedKey> base,
        List<Effect> effects,
        OptionalInt color
    ) {
        public Potion {
            Objects.requireNonNull(base);
            effects = List.copyOf(effects);
            if (effects.size() > 32
                || effects.stream().map(Effect::type).distinct().count() != effects.size()) {
                throw new IllegalArgumentException("Potion effects");
            }
            rgb(color);
        }
    }

    public record Banner(
        String color,
        NamespacedKey pattern
    ) {
        public Banner {
            if (!Objects.requireNonNull(color).matches("[A-Z_]{1,32}")) {
                throw new IllegalArgumentException("Banner dye");
            }
            Objects.requireNonNull(pattern);
        }
    }

    public record Trim(
        NamespacedKey material,
        NamespacedKey pattern
    ) {
        public Trim {
            Objects.requireNonNull(material);
            Objects.requireNonNull(pattern);
        }
    }

    public ItemOptions {
        Objects.requireNonNull(damage);
        Objects.requireNonNull(book);
        Objects.requireNonNull(potion);
        Objects.requireNonNull(trim);
        Objects.requireNonNull(instrument);
        Objects.requireNonNull(ominousLevel);
        Objects.requireNonNull(spawnEgg);
        if (damage.isPresent() && damage.getAsInt() < 0) {
            throw new IllegalArgumentException("Negative damage");
        }
        enchantments = validatedEnchantments(enchantments);
        storedEnchantments = validatedEnchantments(storedEnchantments);
        flags = Set.copyOf(flags);
        if (flags.size() > 64 || flags.stream().anyMatch(f -> !f.matches("[A-Z_]{1,64}"))) {
            throw new IllegalArgumentException("Invalid item flags");
        }
        banner = List.copyOf(banner);
        if (banner.size() > 20) {
            throw new IllegalArgumentException("Banner pattern limit");
        }
        rgb(leatherColor);
        if (ominousLevel.isPresent()
            && (ominousLevel.getAsInt() < 0 || ominousLevel.getAsInt() > 4)) {
            throw new IllegalArgumentException("Ominous amplifier 0-4");
        }
        chargedProjectiles = List.copyOf(chargedProjectiles);
        if (chargedProjectiles.size() > 3
            || chargedProjectiles.stream()
                .anyMatch(
                    x -> !Set.of(
                        "ARROW",
                        "SPECTRAL_ARROW",
                        "TIPPED_ARROW",
                        "FIREWORK_ROCKET"
                    )
                        .contains(x)
                )) {
            throw new IllegalArgumentException("Invalid charged projectile");
        }
        persistentData = Map.copyOf(persistentData);
        if (persistentData.size() > 32) {
            throw new IllegalArgumentException("Persistent data limit");
        }
        persistentData.forEach(
            (key, v) -> {
                if (!key.matches("[a-z0-9._/-]{1,64}")
                    || Set.of("meteor_item", "meteor_item_session").contains(key)) {
                    throw new IllegalArgumentException("Invalid/reserved persistent key");
                }
                switch (v) {
                case DataValue.StringValue text -> {
                    if (text.value().length() > 4096) {
                        throw new IllegalArgumentException("Persistent string limit");
                    }
                }
                case DataValue.BooleanValue ignored -> {
                }
                case DataValue.NumberValue n -> n.value().longValueExact();
                default ->
                    throw new IllegalArgumentException(
                        "Use string, boolean or exact long item tag"
                    );
                }
            }
        );
    }

    private static void rgb(OptionalInt c) {
        if (Objects.requireNonNull(c).isPresent()
            && (c.getAsInt() < 0 || c.getAsInt() > 0xffffff)) {
            throw new IllegalArgumentException("RGB bounds");
        }
    }

    private static Map<NamespacedKey, Integer> validatedEnchantments(
        Map<NamespacedKey, Integer> values
    ) {
        var m = Map.copyOf(values);
        if (m.size() > 64 || m.values().stream().anyMatch(v -> v < 1 || v > 255)) {
            throw new IllegalArgumentException("Enchantment bounds");
        }
        return m;
    }

    public static ItemOptions none() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private OptionalInt damage = OptionalInt.empty(),
            leatherColor = OptionalInt.empty(),
            ominous = OptionalInt.empty();
        private final Map<NamespacedKey, Integer> enchants = new HashMap<>(),
            stored = new HashMap<>();
        private boolean unsafe;
        private final Set<String> flags = new HashSet<>();
        private Optional<Book> book = Optional.empty();
        private Optional<Potion> potion = Optional.empty();
        private List<Banner> banner = List.of();
        private Optional<Trim> trim = Optional.empty();
        private Optional<NamespacedKey> instrument = Optional.empty(), egg = Optional.empty();
        private List<String> charges = List.of();
        private final Map<String, DataValue> persistent = new HashMap<>();

        public Builder damage(int v) {
            damage = OptionalInt.of(v);
            return this;
        }

        public Builder enchant(NamespacedKey id, int level) {
            enchants.put(id, level);
            return this;
        }

        public Builder storedEnchant(NamespacedKey id, int level) {
            stored.put(id, level);
            return this;
        }

        public Builder unsafeEnchantments(boolean v) {
            unsafe = v;
            return this;
        }

        public Builder flag(String v) {
            flags.add(v);
            return this;
        }

        public Builder book(Book v) {
            book = Optional.of(v);
            return this;
        }

        public Builder potion(Potion v) {
            potion = Optional.of(v);
            return this;
        }

        public Builder banner(List<Banner> v) {
            banner = List.copyOf(v);
            return this;
        }

        public Builder trim(Trim v) {
            trim = Optional.of(v);
            return this;
        }

        public Builder leatherColor(int v) {
            leatherColor = OptionalInt.of(v);
            return this;
        }

        public Builder instrument(NamespacedKey v) {
            instrument = Optional.of(v);
            return this;
        }

        public Builder ominousLevel(int v) {
            ominous = OptionalInt.of(v);
            return this;
        }

        public Builder spawnEgg(NamespacedKey v) {
            egg = Optional.of(v);
            return this;
        }

        public Builder chargedProjectiles(List<String> v) {
            charges = List.copyOf(v);
            return this;
        }

        public Builder tag(String key, DataValue value) {
            persistent.put(key, value);
            return this;
        }

        public ItemOptions build() {
            return new ItemOptions(
                damage,
                enchants,
                stored,
                unsafe,
                flags,
                book,
                potion,
                banner,
                trim,
                leatherColor,
                instrument,
                ominous,
                egg,
                charges,
                persistent
            );
        }
    }
}
