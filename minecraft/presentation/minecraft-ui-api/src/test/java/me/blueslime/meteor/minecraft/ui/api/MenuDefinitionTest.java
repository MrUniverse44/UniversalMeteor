package me.blueslime.meteor.minecraft.ui.api;

import me.blueslime.meteor.minecraft.ui.api.MenuDefinition;
import me.blueslime.meteor.actions.api.ActionPlan;
import me.blueslime.meteor.minecraft.items.api.ItemDefinition;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.text.api.Text;
import java.util.*;
import org.junit.jupiter.api.Test;
import me.blueslime.meteor.minecraft.ui.api.MenuClick;
import me.blueslime.meteor.actions.api.ActionContext;
import static org.junit.jupiter.api.Assertions.*;

class MenuDefinitionTest {
    @Test
    void futureNativeGestureDoesNotBecomeAuthorizedPrimaryClick() {
        assertEquals(MenuClick.UNKNOWN, MenuClick.fromNativeName("FUTURE_CLICK"));
        assertEquals(MenuClick.UNKNOWN, MenuClick.fromNativeName(null));
        assertEquals(MenuClick.SHIFT_RIGHT, MenuClick.fromNativeName("SHIFT_RIGHT"));
    }

    @Test
    void invalidSlotsRejectedBeforeNativeAccess() {
        var id = NamespacedKey.parse("test:menu");
        var item = new ItemDefinition(
            NamespacedKey.parse("test:item"),
            "STONE",
            1,
            c -> Text.plain("x"),
            List.of(),
            false,
            Optional.empty(),
            Optional.empty()
        );
        var button = new MenuDefinition.Button(item, c -> true, ActionPlan.empty());
        assertThrows(
            IllegalArgumentException.class,
            () -> new MenuDefinition(id, 1, c -> Text.plain("test"), Map.of(9, button))
        );
        assertEquals(
            Map.of(8, button),
            new MenuDefinition(id, 1, c -> Text.plain("test"), Map.of(8, button)).buttons()
        );
    }

    @Test
    void explicitClickPolicySeparatesVisibilityFromAuthorization() {
        var id = NamespacedKey.parse("test:menu");
        var item = new ItemDefinition(
            id,
            "STONE",
            1,
            c -> Text.plain("Visible"),
            List.of(),
            false,
            Optional.empty(),
            Optional.empty()
        );
        var deny = new MenuDefinition.Interaction(c -> false, ActionPlan.empty(), ActionPlan.empty());
        var button = new MenuDefinition.Button(
            item,
            c -> true,
            Map.of(MenuClick.RIGHT, deny),
            Optional.empty()
        );
        var context = ActionContext.player(UUID.randomUUID(), Map.of());
        assertTrue(button.visible().test(context));
        assertFalse(button.interaction(MenuClick.RIGHT).orElseThrow().condition().test(context));
        assertTrue(button.interaction(MenuClick.LEFT).isEmpty());
        var menu = new MenuDefinition(
            id,
            1,
            c -> Text.plain("Menu"),
            Map.of(0, button),
            c -> false,
            ActionPlan.empty(),
            ActionPlan.empty(),
            ActionPlan.empty(),
            MenuDefinition.Policy.protectedMenu()
        );
        assertFalse(menu.openCondition().test(context));
        assertFalse(menu.policy().allowPlayerInventoryClicks());
    }
}
