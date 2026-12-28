package me.blueslime.meteor.commands.api;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CommandApiTest {
    static final ArgumentKey<Integer> COUNT = ArgumentKey.of("count", Integer.class);
    static final ArgumentKey<String> TEXT = ArgumentKey.of("text", String.class);

    @Test
    void typedArgumentsValidateOptionalGreedyAndDuplicates() {
        assertThrows(
            IllegalArgumentException.class,
            () -> CommandEndpoint.of(
                CommandExecution.caller(),
                c -> CommandResult.success(),
                Argument.optional(COUNT, ArgumentTypes.integer(1, 5)),
                Argument.required(TEXT, ArgumentTypes.STRING)
            )
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> CommandEndpoint.of(
                CommandExecution.caller(),
                c -> CommandResult.success(),
                Argument.greedy(TEXT, true),
                Argument.required(COUNT, ArgumentTypes.integer(0, 5))
            )
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> CommandEndpoint.of(
                CommandExecution.caller(),
                c -> CommandResult.success(),
                Argument.required(TEXT, ArgumentTypes.STRING),
                Argument.optional(TEXT, ArgumentTypes.STRING)
            )
        );
        var endpoint = CommandEndpoint.of(
            CommandExecution.caller(),
            c -> CommandResult.success(),
            Argument.required(COUNT, ArgumentTypes.integer(0, 5)),
            Argument.greedy(TEXT, false)
        );
        assertEquals("/test <count> [text...]", endpoint.usage(List.of("test")));
    }

    @Test
    void literalsAliasesImmutableAndCaseInsensitive() {
        var sub = CommandNode.literal("Sub")
            .aliases("S")
            .executes(CommandExecution.caller(), c -> CommandResult.success())
            .build();
        var node = CommandNode.literal("Main").child(sub).build();
        assertEquals("main", node.literal());
        assertSame(sub, node.child("s").orElseThrow());
        assertThrows(
            IllegalArgumentException.class,
            () -> CommandNode.literal("main")
                .child(sub)
                .child(
                    CommandNode.literal("s")
                        .executes(
                            CommandExecution.caller(),
                            c -> CommandResult.success()
                        )
                        .build()
                )
                .build()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> CommandNode.literal("main").aliases("MAIN")
        );
        assertThrows(UnsupportedOperationException.class, () -> node.children().add(sub));
    }

    @Test
    void builtInTypesStrictAndBounded() throws Exception {
        assertEquals(4, ArgumentTypes.integer(1, 5).parse("4"));
        assertThrows(ArgumentParseException.class, () -> ArgumentTypes.integer(1, 5).parse("6"));
        assertThrows(
            ArgumentParseException.class,
            () -> ArgumentTypes.integer(1, 5).parse("999999999999999")
        );
        assertThrows(ArgumentParseException.class, () -> ArgumentTypes.decimal(0, 5).parse("NaN"));
        assertThrows(
            ArgumentParseException.class,
            () -> ArgumentTypes.UUID_TYPE.parse("1-1-1-1-1")
        );
        assertEquals(true, ArgumentTypes.BOOLEAN.parse("TRUE"));
        assertThrows(ArgumentParseException.class, () -> ArgumentTypes.BOOLEAN.parse("yes"));
    }

    @Test
    void typedValuesNeverSilentlyReturnWrongType() {
        var values = ArgumentValues.of(Map.of(COUNT, 4));
        assertEquals(4, values.require(COUNT));
        assertTrue(values.find(TEXT).isEmpty());
        assertThrows(NoSuchElementException.class, () -> values.require(TEXT));
        assertThrows(ClassCastException.class, () -> ArgumentValues.of(Map.of(COUNT, "wrong")));
    }
}
