package me.blueslime.meteor.bukkit.conditions;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.expressions.api.Expression.Value;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BukkitConditionsTest {
    @Test
    void readsOnlySnapshots() {
        var context = new ActionContext(
            Optional.of(UUID.randomUUID()),
            Map.of("alive", Value.of(true)),
            Map.of("permission:test.use", "true", "mode", "game")
        );
        assertTrue(
            BukkitConditions.all(
                List.of(
                    BukkitConditions.permission("test.use"),
                    BukkitConditions.exists("alive"),
                    BukkitConditions.context("mode", "game")
                )
            )
                .test(context)
        );
        assertFalse(
            BukkitConditions.any(
                List.of(
                    BukkitConditions.permission("admin"),
                    BukkitConditions.exists("missing")
                )
            )
                .test(context)
        );
    }
}
