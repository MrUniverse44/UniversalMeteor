package me.blueslime.meteor.minecraft.ui.api;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.minecraft.items.api.ItemDefinition;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.text.api.Text;
import java.util.*;
import java.util.function.*;

/** Immutable compiled menu. Authorization and visibility are separate from click actions. */
public record MenuDefinition(
    NamespacedKey id,
    int rows,
    Function<ActionContext, Text> title,
    Map<Integer, Button> buttons,
    Predicate<ActionContext> openCondition,
    ActionPlan onOpen,
    ActionPlan onDenied,
    ActionPlan onClose,
    Policy policy
) {
    /**
     * Top inventory always protected. Optional lower inventory changes are restricted to local
     * clicks/drags that cannot transfer into the menu.
     */
    public record Policy(
        boolean allowPlayerInventoryClicks,
        boolean allowPlayerInventoryDrag
    ) {
        public static Policy protectedMenu() {
            return new Policy(false, false);
        }
    }

    public record Interaction(
        Predicate<ActionContext> condition,
        ActionPlan allowed,
        ActionPlan denied
    ) {
        public Interaction {
            Objects.requireNonNull(condition);
            Objects.requireNonNull(allowed);
            Objects.requireNonNull(denied);
        }
    }

    public record Button(
        ItemDefinition item,
        Predicate<ActionContext> visible,
        Map<MenuClick, Interaction> interactions,
        Optional<Interaction> fallback
    ) {
        public Button {
            Objects.requireNonNull(item);
            Objects.requireNonNull(visible);
            interactions = Map.copyOf(interactions);
            Objects.requireNonNull(fallback);
        }

        public Button(ItemDefinition item, Predicate<ActionContext> condition, ActionPlan plan) {
            this(
                item,
                condition,
                standardClicks(new Interaction(condition, plan, ActionPlan.empty())),
                Optional.empty()
            );
        }

        private static Map<MenuClick, Interaction> standardClicks(Interaction click) {
            return Map.of(
                MenuClick.LEFT,
                click,
                MenuClick.RIGHT,
                click,
                MenuClick.SHIFT_LEFT,
                click,
                MenuClick.SHIFT_RIGHT,
                click
            );
        }

        public Optional<Interaction> interaction(MenuClick click) {
            return Optional.ofNullable(interactions.get(click)).or(() -> fallback);
        }
    }

    public MenuDefinition {
        Objects.requireNonNull(id);
        if (rows < 1 || rows > 6) {
            throw new IllegalArgumentException("Rows must be 1-6");
        }
        Objects.requireNonNull(title);
        buttons = Map.copyOf(buttons);
        if (buttons.keySet().stream().anyMatch(i -> i < 0 || i >= rows * 9)) {
            throw new IllegalArgumentException("Invalid button slot");
        }
        Objects.requireNonNull(openCondition);
        Objects.requireNonNull(onOpen);
        Objects.requireNonNull(onDenied);
        Objects.requireNonNull(onClose);
        Objects.requireNonNull(policy);
    }

    public MenuDefinition(
        NamespacedKey id,
        int rows,
        Function<ActionContext, Text> title,
        Map<Integer, Button> buttons
    ) {
        this(
            id,
            rows,
            title,
            buttons,
            c -> true,
            ActionPlan.empty(),
            ActionPlan.empty(),
            ActionPlan.empty(),
            Policy.protectedMenu()
        );
    }
}
