package me.blueslime.meteor.configuration.api;

import me.blueslime.meteor.serialization.api.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ConfigurationSchemaTest {
    static final ConfigKey<Integer> PORT = ConfigKey.defaulted("server.port", Codecs.INT, 25565)
        .check(p -> p > 0 && p <= 65535, "Port outside valid range");
    static final ConfigKey<String> NAME = ConfigKey.required("server.name", Codecs.STRING);
    static final ConfigKey<Optional<String>> DESCRIPTION = ConfigKey
        .defaulted("description", Codecs.optional(Codecs.STRING), Optional.empty());
    static final ConfigKey<List<String>> MOTDS = ConfigKey
        .defaulted("motds", Codecs.list(Codecs.STRING), List.of("Welcome"));
    static final ConfigurationSchema SCHEMA = ConfigurationSchema.of(PORT, NAME, DESCRIPTION, MOTDS);

    @Test
    void typedDefaultsPreserveUnknownAndNeverModifyInput() {
        var source = DataValue.object(
            Map.of(
                "server",
                DataValue.object(Map.of("name", DataValue.string("SuitMC"))),
                "future",
                DataValue.number(99)
            )
        );
        var values = SCHEMA.validate(source);
        assertEquals(25565, values.get(PORT));
        assertEquals("SuitMC", values.get(NAME));
        assertEquals(Optional.empty(), values.get(DESCRIPTION));
        assertEquals(List.of("Welcome"), values.get(MOTDS));
        assertEquals(DataValue.number(99), values.document().values().get("future"));
        assertEquals(DataValue.nil(), values.document().values().get("description"));
        assertTrue(ConfigTree.find(source, PORT.path()).isEmpty());
        assertThrows(
            IllegalArgumentException.class,
            () -> values.get(ConfigKey.required("server.port", Codecs.INT))
        );
    }

    @Test
    void collectErrorsAndNeverReplaceExplicitNullOrWrongType() {
        var input = DataValue.object(
            Map.of(
                "server",
                DataValue.object(
                    Map.of(
                        "port",
                        DataValue.nil(),
                        "name",
                        DataValue.number(1)
                    )
                ),
                "motds",
                DataValue.string("not-a-list")
            )
        );
        var failure = assertThrows(ConfigurationValidationException.class, () -> SCHEMA.validate(input));
        assertEquals(
            Set.of("server.port", "server.name", "motds"),
            failure.issues().stream()
                .map(ConfigurationIssue::path)
                .collect(java.util.stream.Collectors.toSet())
        );
        var blocked = DataValue.object(Map.of("server", DataValue.string("not-an-object")));
        assertThrows(ConfigurationValidationException.class, () -> SCHEMA.validate(blocked));
        assertThrows(
            ConfigurationValidationException.class,
            () -> ConfigTree.set(blocked, PORT.path(), DataValue.number(1))
        );
    }

    @Test
    void strictUnknownRejectsUnknownNestedAndNotDynamicMapContents() {
        var extras = ConfigKey.defaulted("extras", Codecs.map(Codecs.STRING), Map.of());
        var schema = ConfigurationSchema.of(ConfigurationSchema.UnknownKeys.REJECT, PORT, NAME, extras);
        var valid = DataValue.object(
            Map.of(
                "server",
                DataValue.object(Map.of("name", DataValue.string("ok"))),
                "extras",
                DataValue.object(
                    Map.of("arbitrary", DataValue.string("allowed"))
                )
            )
        );
        assertEquals("allowed", schema.validate(valid).get(extras).get("arbitrary"));
        var invalid = ConfigTree.set(valid, ConfigPath.parse("server.typo"), DataValue.bool(true));
        var ex = assertThrows(
            ConfigurationValidationException.class,
            () -> schema.validate(invalid)
        );
        assertTrue(ex.issues().stream().anyMatch(i -> i.path().equals("server.typo")));
    }

    @Test
    void literalDottedKeyAndOverlapValidation() {
        var literal = ConfigKey.required(ConfigPath.of("server.port"), Codecs.STRING);
        var schema = ConfigurationSchema.of(PORT, literal);
        var values = schema.validate(
            DataValue.object(Map.of("server.port", DataValue.string("literal")))
        );
        assertEquals("literal", values.get(literal));
        assertEquals(25565, values.get(PORT));
        assertThrows(IllegalArgumentException.class, () -> ConfigurationSchema.of(PORT, PORT));
        assertThrows(
            IllegalArgumentException.class,
            () -> ConfigurationSchema.of(PORT, ConfigKey.required("server", Codecs.OBJECT))
        );
        assertThrows(IllegalArgumentException.class, () -> ConfigPath.parse("a..b"));
    }

    @Test
    void invalidDefaultsAndRangeRejectAtAppropriateStage() {
        assertThrows(
            ConfigurationValidationException.class,
            () -> ConfigurationSchema.of(
                ConfigKey.defaulted("port", Codecs.INT, 0)
                    .check(p -> p > 0, "positive required")
            )
        );
        var source = DataValue.object(
            Map.of(
                "server",
                DataValue.object(
                    Map.of(
                        "port",
                        DataValue.number(-1),
                        "name",
                        DataValue.string("name")
                    )
                )
            )
        );
        var ex = assertThrows(ConfigurationValidationException.class, () -> SCHEMA.validate(source));
        assertEquals("Port outside valid range", ex.issues().getFirst().message());
        var absent = assertThrows(
            ConfigurationValidationException.class,
            () -> SCHEMA.validate(DataValue.object())
        );
        assertTrue(
            absent.issues().stream()
                .anyMatch(
                    i -> i.path().equals("server.name")
                        && i.message().contains("missing")
                )
        );
    }
}
