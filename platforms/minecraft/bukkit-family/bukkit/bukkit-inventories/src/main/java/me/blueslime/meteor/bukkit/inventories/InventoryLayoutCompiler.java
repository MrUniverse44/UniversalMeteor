package me.blueslime.meteor.bukkit.inventories;

import me.blueslime.meteor.minecraft.items.api.ItemDefinition;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;

/** Compile fixed and first-empty player placements without retaining a native Inventory. */
public final class InventoryLayoutCompiler {
    private InventoryLayoutCompiler() {}

    public sealed interface Placement permits Exact, Hotbar, Armor, Offhand, FirstEmpty {}

    public record Exact(
        int slot
    ) implements Placement {
        public Exact {
            if (slot < 0 || slot > 40) {
                throw new IllegalArgumentException("Player inventory slot 0-40");
            }
        }
    }

    public record Hotbar(
        int index
    ) implements Placement {
        public Hotbar {
            if (index < 0 || index > 8) {
                throw new IllegalArgumentException("Hotbar index 0-8");
            }
        }
    }

    public enum Armor implements Placement {
        BOOTS(36),
        LEGGINGS(37),
        CHESTPLATE(38),
        HELMET(39);

        private final int slot;

        Armor(int slot) {
            this.slot = slot;
        }
    }

    public record Offhand() implements Placement {}

    public record FirstEmpty(
        List<Integer> candidates
    ) implements Placement {
        public FirstEmpty {
            candidates = List.copyOf(candidates);
            if (candidates.isEmpty()
                || candidates.size() > 36
                || candidates.stream().anyMatch(i -> i < 0 || i > 35)
                || new HashSet<>(candidates).size() != candidates.size()) {
                throw new IllegalArgumentException("First-empty candidates");
            }
        }

        public static FirstEmpty storage() {
            return new FirstEmpty(java.util.stream.IntStream.range(0, 36).boxed().toList());
        }
    }

    public record Entry(
        ItemDefinition item,
        Placement placement
    ) {
        public Entry {
            Objects.requireNonNull(item);
            Objects.requireNonNull(placement);
        }
    }

    public record Result(
        Map<Integer, ItemDefinition> slots,
        List<NamespacedKey> skipped
    ) {
        public Result {
            slots = Map.copyOf(slots);
            skipped = List.copyOf(skipped);
        }
    }

    /**
     * Explicit placements reserve their positions before ordered first-empty placements. Occupied
     * means foreign, not previously managed items.
     */
    public static Result compile(
        List<Entry> entries,
        Set<Integer> occupied,
        boolean replaceOccupied
    ) {
        entries = List.copyOf(entries);
        occupied = Set.copyOf(occupied);
        if (entries.size() > 41 || occupied.stream().anyMatch(i -> i < 0 || i > 40)) {
            throw new IllegalArgumentException("Inventory layout bounds");
        }
        var reserved = new HashSet<Integer>();
        var slots = new LinkedHashMap<Integer, ItemDefinition>();
        var skipped = new ArrayList<NamespacedKey>();
        var flexible = new ArrayList<Entry>();
        for (var entry : entries) {
            Integer slot = switch (entry.placement()) {
            case Exact p -> p.slot();
            case Hotbar p -> p.index();
            case Armor p -> p.slot;
            case Offhand p -> 40;
            case FirstEmpty p -> null;
            };
            if (slot == null) {
                flexible.add(entry);
                continue;
            }
            if (!reserved.add(slot)) {
                throw new IllegalArgumentException("Duplicate explicit slot " + slot);
            }
            if (!replaceOccupied && occupied.contains(slot)) {
                skipped.add(entry.item().id());
            } else {
                slots.put(slot, entry.item());
            }
        }
        for (var e : flexible) {
            var placement = (FirstEmpty) e.placement();
            Integer slot = null;
            for (int candidate : placement.candidates()) {
                if (!reserved.contains(candidate) && !occupied.contains(candidate)) {
                    slot = candidate;
                    break;
                }
            }
            if (slot == null) {
                skipped.add(e.item().id());
            } else {
                reserved.add(slot);
                slots.put(slot, e.item());
            }
        }
        return new Result(slots, skipped);
    }

    /** Exact locale, language, then caller-supplied global definition. All immutable. */
    public static List<Entry> localized(
        Map<Locale, List<Entry>> definitions,
        List<Entry> fallback,
        Locale locale
    ) {
        var exact = definitions.get(locale);
        if (exact != null) {
            return List.copyOf(exact);
        }
        var language = definitions.get(Locale.forLanguageTag(locale.getLanguage()));
        return List.copyOf(language == null ? fallback : language);
    }
}
