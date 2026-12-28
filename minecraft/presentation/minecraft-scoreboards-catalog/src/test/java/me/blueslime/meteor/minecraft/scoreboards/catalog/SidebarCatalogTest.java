package me.blueslime.meteor.minecraft.scoreboards.catalog;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.text.api.Text;
import java.util.*;

class SidebarCatalogTest {
    private SidebarCatalog.Definition def(
        String id,
        int priority,
        Optional<Locale> locale,
        boolean allowed,
        String title
    ) {
        return new SidebarCatalog.Definition(
            NamespacedKey.parse("test:" + id),
            priority,
            locale,
            c -> allowed,
            c -> Text.plain(title),
            List.of(c -> Text.plain("line"))
        );
    }

    @Test
    void priorityAndLocaleTieBreak() {
        var catalog = new SidebarCatalog();
        catalog.replace(
            List.of(
                def("base", 1, Optional.empty(), true, "fallback"),
                def("spanish", 1, Optional.of(Locale.forLanguageTag("es")), true, "hola"),
                def(
                    "exact",
                    1,
                    Optional.of(Locale.forLanguageTag("es-EC")),
                    true,
                    "ecuador"
                ),
                def("blocked", 20, Optional.empty(), false, "not")
            )
        );
        var ctx = new ActionContext(
            Optional.of(UUID.randomUUID()),
            Map.of(),
            Map.of("locale", "es-EC")
        );
        assertEquals("ecuador", catalog.select(ctx).orElseThrow().title().plain());
        var german = new ActionContext(Optional.of(UUID.randomUUID()), Map.of(), Map.of("locale", "de"));
        assertEquals("fallback", catalog.select(german).orElseThrow().title().plain());
    }

    @Test
    void rejectDuplicateAndPreservePrior() {
        var catalog = new SidebarCatalog();
        var def = def("base", 1, Optional.empty(), true, "base");
        catalog.replace(List.of(def));
        assertThrows(IllegalArgumentException.class, () -> catalog.replace(List.of(def, def)));
        assertEquals(
            "base",
            catalog.select(ActionContext.player(UUID.randomUUID(), Map.of()))
                .orElseThrow()
                .title()
                .plain()
        );
    }

    @Test
    void indexedSelectionMatchesReferenceAcrossLocalesPrioritiesAndDeniedRules() {
        var random = new Random(8102L);
        var locales = List.of(
            Locale.forLanguageTag("es"),
            Locale.forLanguageTag("es-EC"),
            Locale.forLanguageTag("en"),
            Locale.forLanguageTag("en-US"),
            Locale.forLanguageTag("zh-Hant")
        );
        var definitions = new ArrayList<SidebarCatalog.Definition>();
        for (int i = 0; i < 1000; i++) {
            var locale = random.nextInt(4) == 0
                ? Optional.<Locale>empty()
                : Optional.of(locales.get(random.nextInt(locales.size())));
            definitions.add(
                def(
                    "rule_" + i,
                    random.nextInt(12),
                    locale,
                    random.nextInt(6) == 0,
                    "rule_" + i
                )
            );
        }
        var catalog = new SidebarCatalog();
        catalog.replace(definitions);
        for (String tag : List.of(
            "es",
            "es-EC",
            "es-PE",
            "en",
            "en-US",
            "en-GB",
            "de-DE",
            "zh-Hant",
            "zh-Hant-TW",
            "und"
        )) {
            var locale = Locale.forLanguageTag(tag);
            var context = new ActionContext(
                Optional.of(UUID.randomUUID()),
                Map.of(),
                Map.of("locale", tag)
            );
            record Candidate(
                SidebarCatalog.Definition definition,
                int specificity
            ) {}
            var expected = definitions.stream()
                .map(
                    d -> new Candidate(
                        d,
                        d.locale()
                            .map(
                                l -> l.equals(locale)
                                    ? 2
                                    : l.getLanguage()
                                        .equals(
                                            locale
                                                .getLanguage()
                                        )
                                        && l.getCountry()
                                            .isBlank()
                                        && l.getScript()
                                            .isBlank()
                                                ? 1
                                                : -1
                            )
                            .orElse(0)
                    )
                )
                .filter(c -> c.specificity() >= 0)
                .sorted(
                    Comparator.comparingInt(
                        (Candidate c) -> c.definition().priority()
                    )
                        .reversed()
                        .thenComparing(
                            Comparator.comparingInt(Candidate::specificity)
                                .reversed()
                        )
                        .thenComparing(c -> c.definition().id())
                )
                .map(Candidate::definition)
                .filter(d -> d.condition().test(context))
                .map(d -> d.title().apply(context).plain())
                .findFirst();
            assertEquals(expected, catalog.select(context).map(f -> f.title().plain()), tag);
        }
    }
}
