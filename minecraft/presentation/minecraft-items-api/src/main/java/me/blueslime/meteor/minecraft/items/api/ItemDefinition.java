package me.blueslime.meteor.minecraft.items.api;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.skins.api.SkinTexture;
import me.blueslime.meteor.text.api.Text;
import java.util.*;
import java.util.function.Function;

/** Immutable compiled configuration. No retained ItemStack or ItemMeta. */
public record ItemDefinition(
    NamespacedKey id,
    String material,
    int amount,
    Function<ActionContext, Text> name,
    List<Function<ActionContext, Text>> lore,
    boolean unbreakable,
    Optional<Integer> customModelData,
    Optional<SkinTexture> skin,
    ItemOptions options
) {
    public ItemDefinition {
        Objects.requireNonNull(id);
        if (Objects.requireNonNull(material).isBlank() || amount < 1 || amount > 99) {
            throw new IllegalArgumentException("Invalid item");
        }
        Objects.requireNonNull(name);
        lore = List.copyOf(lore);
        if (lore.size() > 128) {
            throw new IllegalArgumentException("Lore limit");
        }
        Objects.requireNonNull(customModelData);
        Objects.requireNonNull(skin);
        Objects.requireNonNull(options);
    }

    public ItemDefinition(
        NamespacedKey id,
        String material,
        int amount,
        Function<ActionContext, Text> name,
        List<Function<ActionContext, Text>> lore,
        boolean unbreakable,
        Optional<Integer> customModelData,
        Optional<SkinTexture> skin
    ) {
        this(
            id,
            material,
            amount,
            name,
            lore,
            unbreakable,
            customModelData,
            skin,
            ItemOptions.none()
        );
    }
}
