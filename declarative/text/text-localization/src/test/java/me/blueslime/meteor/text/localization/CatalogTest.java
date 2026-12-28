package me.blueslime.meteor.text.localization;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.placeholders.api.*;
import java.util.*;

class CatalogTest {
    @Test
    void localeFallbackAndAtomicity() {
        var key = new MessageCatalog.Key(
            "welcome",
            ExpressionSchema.standard(Map.of()),
            Set.of("player")
        );
        var c = new MessageCatalog(Locale.ENGLISH, List.of(key));
        c.reload(
            Map.of(
                Locale.ENGLISH,
                Map.of("welcome", "Hello ${player}"),
                Locale.forLanguageTag("es"),
                Map.of("welcome", "Hola ${player}")
            )
        );
        var t = c.template(Locale.forLanguageTag("es-EC"), key);
        assertEquals(
            "Hola &c",
            t.render(
                (id, ctx) -> Optional.of("&c"),
                PlaceholderContext.empty(),
                ExpressionRuntime.standard(),
                Map.of()
            )
                .plain()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> c.reload(Map.of(Locale.ENGLISH, Map.of("welcome", "${missing}")))
        );
        assertSame(t, c.template(Locale.forLanguageTag("es-EC"), key));
    }
}
