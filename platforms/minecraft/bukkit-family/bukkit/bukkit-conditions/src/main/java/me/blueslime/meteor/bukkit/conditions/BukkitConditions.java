package me.blueslime.meteor.bukkit.conditions;

import java.util.*;
import java.util.function.Predicate;
import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.actions.compiler.ActionCompiler;
import me.blueslime.meteor.expressions.api.Expression.Type;

/**
 * Conditions evaluate detached snapshots. Permission reads never access Bukkit from worker threads.
 */
public final class BukkitConditions {
    private BukkitConditions() {}

    public static Predicate<ActionContext> permission(String node) {
        if (node.isBlank()) {
            throw new IllegalArgumentException("Blank permission");
        }
        return c -> Boolean.parseBoolean(c.attributes().get("permission:" + node));
    }

    public static Predicate<ActionContext> exists(String variable) {
        return c -> c.variables().containsKey(variable);
    }

    public static Predicate<ActionContext> context(String id, String expected) {
        return c -> Objects.equals(c.attributes().get(id), expected);
    }

    public static Predicate<ActionContext> expression(
        String source,
        ActionCompiler.Compilation compilation
    ) {
        var e = compilation.expression(source);
        if (e.type() != Type.BOOLEAN) {
            throw new IllegalArgumentException("Boolean condition required");
        }
        return c -> compilation.expressions().evaluate(e, c.variables()).bool();
    }

    public static Predicate<ActionContext> all(List<Predicate<ActionContext>> items) {
        var copy = List.copyOf(items);
        return c -> copy.stream().allMatch(p -> p.test(c));
    }

    public static Predicate<ActionContext> any(List<Predicate<ActionContext>> items) {
        var copy = List.copyOf(items);
        return c -> copy.stream().anyMatch(p -> p.test(c));
    }
}
