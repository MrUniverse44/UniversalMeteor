package me.blueslime.meteor.platforms.localization.yaml;

import me.blueslime.meteor.platforms.runtime.host.ProjectPaths;
import me.blueslime.meteor.text.localization.MessageCatalog;
import me.blueslime.meteor.expressions.api.ExpressionSchema;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.placeholders.api.PlaceholderContext;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LanguageFilesTest {
    @TempDir
    Path root;
    final MessageCatalog.Key HELLO = new MessageCatalog.Key(
        "messages.hello",
        ExpressionSchema.standard(Map.of()),
        Set.of()
    );
    final MessageCatalog.Key LINES = new MessageCatalog.Key(
        "messages.lines",
        ExpressionSchema.standard(Map.of()),
        Set.of()
    );

    String render(LanguageFiles.Snapshot s, Locale locale, MessageCatalog.Key key) {
        return s.catalog()
            .template(locale, key)
            .render(
                (name, ctx) -> Optional.empty(),
                PlaceholderContext.empty(),
                ExpressionRuntime.standard(),
                Map.of()
            )
            .plain();
    }

    @Test
    void dynamicDefaultsNestedAndListMessagesAtomicReload() throws Exception {
        Path folder = Files.createDirectory(root.resolve("i18n"));
        Files.writeString(
            folder.resolve("en_US.yml"),
            "messages:\n  hello: Admin\n  lines: [One, Two]\n"
        );
        var locale = Locale.US;
        var files = LanguageFiles.dynamic(
            new ProjectPaths(root),
            Path.of("i18n"),
            locale,
            Map.of(
                locale,
                "/i18n/en-US.yml",
                new Locale.Builder().setLanguage("es").build(),
                "i18n/es.yml"
            ),
            List.of(HELLO, LINES)
        );
        var first = files.initialize(
            name -> {
                assertEquals("i18n/es.yml", name);
                return new ByteArrayInputStream(
                    "messages:\n  hello: Hola\n  lines: [Uno, Dos]\n"
                        .getBytes(StandardCharsets.UTF_8)
                );
            }
        );
        assertEquals("Admin", render(first, Locale.US, HELLO));
        assertEquals("Hola", render(first, Locale.forLanguageTag("es-EC"), HELLO));
        assertEquals("One\nTwo", render(first, Locale.US, LINES));
        assertEquals("Admin", first.raw(Locale.US).string("messages.hello", "missing"));
        Files.writeString(folder.resolve("es.yml"), "messages:\n  hello: Nuevo\n  lines: [3]\n");
        assertThrows(IllegalArgumentException.class, files::reload);
        assertSame(first, files.snapshot());
        assertEquals("Hola", render(files.snapshot(), Locale.forLanguageTag("es"), HELLO));
        Files.writeString(
            folder.resolve("es.yml"),
            "messages:\n  hello: Nuevo\n  lines: [Uno, Dos]\n"
        );
        var second = files.fallback(Locale.forLanguageTag("es"));
        assertEquals("Nuevo", render(second, Locale.FRANCE, HELLO));
        assertEquals(
            "Hola",
            render(first, Locale.forLanguageTag("es"), HELLO)
        ); // retained immutable catalog
        Files.writeString(folder.resolve("en-US.yml"), "messages: {}\n");
        assertThrows(IOException.class, files::reload);
        assertSame(second, files.snapshot());
    }

    @Test
    void staticTemplateNeverOverwritesAndFallbackChange() throws Exception {
        var paths = new ProjectPaths(root);
        var files = LanguageFiles.staticFile(
            paths,
            Path.of("messages.yml"),
            Locale.ENGLISH,
            "/messages.yml",
            List.of(HELLO, LINES)
        );
        files.initialize(
            name -> new ByteArrayInputStream(
                "messages:\n  hello: Start\n  lines: [A,B]\n"
                    .getBytes(StandardCharsets.UTF_8)
            )
        );
        assertEquals("Start", render(files.snapshot(), Locale.FRANCE, HELLO));
        Files.writeString(
            root.resolve("messages.yml"),
            "messages:\n  hello: Edited\n  lines: [C,D]\n"
        );
        files.initialize(
            name -> {
                throw new AssertionError("existing resource replaced");
            }
        );
        assertEquals("Edited", render(files.snapshot(), Locale.ENGLISH, HELLO));
        files.fallback(Locale.FRENCH);
        assertEquals(Locale.FRENCH, files.snapshot().fallback());
    }
}
