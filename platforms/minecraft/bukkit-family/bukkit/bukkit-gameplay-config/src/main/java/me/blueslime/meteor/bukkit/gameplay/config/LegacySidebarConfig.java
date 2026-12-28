package me.blueslime.meteor.bukkit.gameplay.config;

import me.blueslime.meteor.minecraft.scoreboards.catalog.SidebarCatalog;
import me.blueslime.meteor.configuration.yaml.YamlFormat;
import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;
import java.util.function.*;
import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.text.api.Text;

/** Strict translator of v3 Scoreboard.findAllStatic/findAllDynamic YAML trees. */
public final class LegacySidebarConfig {
    @FunctionalInterface
    public interface AnimationFactory {
        Function<ActionContext, Text> compile(
            DataValue source,
            GameplayBindings bindings,
            LongSupplier elapsedNanos
        );
    }

    private final GameplayBindings bindings;
    private final LongSupplier monotonic;
    private final Map<String, AnimationFactory> custom;

    public LegacySidebarConfig(GameplayBindings bindings) {
        this(bindings, System::nanoTime, Map.of());
    }

    public LegacySidebarConfig(
        GameplayBindings bindings,
        LongSupplier monotonic,
        Map<String, AnimationFactory> custom
    ) {
        this.bindings = Objects.requireNonNull(bindings);
        this.monotonic = Objects.requireNonNull(monotonic);
        var types = new HashMap<String, AnimationFactory>();
        custom.forEach(
            (key, value) -> {
                if (types.putIfAbsent(
                    key.toUpperCase(Locale.ROOT),
                    Objects.requireNonNull(value)
                ) != null) {
                    throw new IllegalArgumentException("Duplicate animation factory");
                }
            }
        );
        this.custom = Map.copyOf(types);
    }

    public List<SidebarCatalog.Definition> staticYaml(String source) {
        return compile(new YamlFormat().decode(source), false);
    }

    public List<SidebarCatalog.Definition> localizedYaml(String source) {
        return compile(new YamlFormat().decode(source), true);
    }

    public List<SidebarCatalog.Definition> compile(DataValue tree, boolean localized) {
        var root = ConfigNode.of("$", tree);
        root.only("scoreboards", "animations");
        if (!root.has("scoreboards")) {
            throw root.fail("Missing scoreboards");
        }
        var animations = new SidebarAnimations(root.child("animations"), bindings, monotonic, custom);
        var boards = root.child("scoreboards");
        var result = new ArrayList<SidebarCatalog.Definition>();
        if (!localized) {
            compileBoards(boards, Optional.empty(), result, animations);
        } else {
            for (String locale : boards.keys()) {
                var parsed = Locale.forLanguageTag(locale.replace('_', '-'));
                if (parsed.getLanguage().isBlank()
                    || !locale.matches("[a-zA-Z]{2,8}([_-][a-zA-Z0-9]{2,8})*")) {
                    throw boards.fail("Invalid locale " + locale);
                }
                compileBoards(boards.child(locale), Optional.of(parsed), result, animations);
            }
        }
        // Validate duplicates/rule capacity before returning any candidate.
        new SidebarCatalog().replace(result);
        return List.copyOf(result);
    }

    private void compileBoards(
        ConfigNode boards,
        Optional<Locale> locale,
        List<SidebarCatalog.Definition> out,
        SidebarAnimations animations
    ) {
        for (String id : boards.keys()) {
            var n = boards.child(id);
            n.only("priority", "title", "lines", "display-conditions", "display-conditions-mode");
            try {
                out.add(
                    new SidebarCatalog.Definition(
                        bindings.id(id),
                        n.integer("priority", 0),
                        locale,
                        bindings.conditions(
                            n.strings("display-conditions"),
                            n.text("display-conditions-mode", "all")
                        ),
                        animations.template(n.text("title", " ")),
                        n.strings("lines").stream().map(animations::template).toList()
                    )
                );
            } catch (RuntimeException e) {
                throw new IllegalArgumentException(n.path() + ": " + e.getMessage(), e);
            }
        }
    }
}
