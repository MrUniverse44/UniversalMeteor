package me.blueslime.meteor.minecraft.scoreboards.catalog;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.scoreboards.api.SidebarFrame;
import me.blueslime.meteor.text.api.Text;

import java.util.*;
import java.util.function.*;

/**
 * Atomic localized rules. All ordering/indexing happens once on replace, not in each viewer's
 * refresh. Readers merge three relevant immutable sorted buckets and evaluate conditions lazily in
 * precedence order.
 */
public final class SidebarCatalog {
    public record Definition(
        NamespacedKey id,
        int priority,
        Optional<Locale> locale,
        Predicate<ActionContext> condition,
        Function<ActionContext, Text> title,
        List<Function<ActionContext, Text>> lines
    ) {
        public Definition {
            Objects.requireNonNull(id);
            Objects.requireNonNull(locale);
            Objects.requireNonNull(condition);
            Objects.requireNonNull(title);
            lines = List.copyOf(lines);
            if (lines.size() > 15) {
                throw new IllegalArgumentException("Sidebar line limit");
            }
        }
    }

    private record Identity(
        NamespacedKey id,
        Optional<Locale> locale
    ) {}

    private record Rules(
        List<Definition> defaults,
        Map<Locale, List<Definition>> exact,
        Map<String, List<Definition>> language
    ) {
        private static final Rules EMPTY = new Rules(List.of(), Map.of(), Map.of());
    }

    private static final Comparator<Definition> ORDER = Comparator.comparingInt(Definition::priority).reversed()
        .thenComparing(Definition::id);
    private volatile Rules rules = Rules.EMPTY;

    public void replace(Collection<Definition> values) {
        var candidates = List.copyOf(values);
        if (candidates.size() > 1024) {
            throw new IllegalArgumentException("Sidebar rule limit");
        }
        var unique = new HashSet<Identity>();
        var exact = new HashMap<Locale, List<Definition>>();
        var languages = new HashMap<String, List<Definition>>();
        var defaults = new ArrayList<Definition>();
        for (var definition : candidates) {
            if (!unique.add(new Identity(definition.id(), definition.locale()))) {
                throw new IllegalArgumentException(
                    "Duplicate sidebar ID/locale: " + definition.id()
                );
            }
            if (definition.locale().isEmpty()) {
                defaults.add(definition);
                continue;
            }
            var locale = definition.locale().orElseThrow();
            exact.computeIfAbsent(locale, ignored -> new ArrayList<>()).add(definition);
            if (locale.getCountry().isBlank() && locale.getScript().isBlank()) {
                languages
                    .computeIfAbsent(locale.getLanguage(), ignored -> new ArrayList<>())
                    .add(definition);
            }
        }
        defaults.sort(ORDER);
        rules = new Rules(List.copyOf(defaults), freeze(exact), freeze(languages));
    }

    private static <K> Map<K, List<Definition>> freeze(Map<K, List<Definition>> buckets) {
        buckets.replaceAll(
            (ignored, values) -> {
                values.sort(ORDER);
                return List.copyOf(values);
            }
        );
        return Map.copyOf(buckets);
    }

    public Optional<SidebarFrame> select(ActionContext context) {
        Objects.requireNonNull(context);
        context.check();
        var snapshot = rules;
        Locale locale = Locale.forLanguageTag(context.attributes().getOrDefault("locale", "und"));
        var exact = snapshot.exact().getOrDefault(locale, List.of());
        var language = snapshot.language().getOrDefault(locale.getLanguage(), List.of());
        var defaults = snapshot.defaults();
        int ei = 0, li = 0, di = 0;

        // Starting from highest specificity means a tied priority stays with
        // that bucket. Within each bucket IDs are already sorted.
        while (true) {
            while (li < language.size() && language.get(li).locale().orElseThrow().equals(locale)) {
                li++;
            }
            Definition selected = ei < exact.size() ? exact.get(ei) : null;
            int bucket = 2;
            if (li < language.size()
                && (selected == null || language.get(li).priority() > selected.priority())) {
                selected = language.get(li);
                bucket = 1;
            }
            if (di < defaults.size()
                && (selected == null || defaults.get(di).priority() > selected.priority())) {
                selected = defaults.get(di);
                bucket = 0;
            }
            if (selected == null) {
                return Optional.empty();
            }
            switch (bucket) {
            case 2 -> ei++;
            case 1 -> li++;
            default -> di++;
            }
            context.check();
            if (selected.condition().test(context)) {
                var title = selected.title().apply(context);
                var lines = new ArrayList<Text>(selected.lines().size());
                for (var line : selected.lines()) {
                    lines.add(line.apply(context));
                }
                return Optional.of(new SidebarFrame(title, lines));
            }
        }
    }
}
