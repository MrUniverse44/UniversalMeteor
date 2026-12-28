package me.blueslime.meteor.standalone.commands;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import me.blueslime.meteor.standalone.core.StandaloneHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class StandaloneConsoleTest {
    @TempDir
    Path root;

    @Test
    void restrictedPermissionsExplicitAdminSourceAndConsoleLoop() throws Exception {
        var identity = MeteorIdentity.of("test:console", "1.0.0");
        try (var host = StandaloneHost.builder(identity, root)
            .feature(StandaloneCommands.feature())
            .build()) {
            host.start();
            var console = host.services().require(StandaloneConsole.class);
            var commands = host.services().require(CommandService.class);
            var text = ArgumentKey.of("text", String.class);
            try (var scope = commands.openScope(NamespacedKey.parse("test:console"))) {
                scope.register(
                    new CommandDefinition(
                        NamespacedKey.parse("test:echo"),
                        CommandNode.literal("echo")
                            .permission("echo")
                            .executes(
                                CommandExecution.source(),
                                c -> CommandResult.success(
                                    c.argument(text)
                                        + ":"
                                        + host.scheduler()
                                            .isOn(
                                                ExecutionTarget
                                                    .global()
                                            )
                                ),
                                Argument.greedy(text, true)
                            )
                            .build()
                    )
                );
                assertEquals(
                    CommandStatus.DENIED,
                    console.dispatch(ConsoleSource.restricted("guest", Set.of()), "echo hi")
                        .toCompletableFuture()
                        .get(3, TimeUnit.SECONDS)
                        .status()
                );
                var admin = ConsoleSource.localAdministrator("local");
                var reader = new StringReader(
                    ":complete ec"
                        + System.lineSeparator()
                        + "echo hello world"
                        + System.lineSeparator()
                        + ":quit"
                        + System.lineSeparator()
                );
                var writer = new StringWriter();
                assertEquals(
                    StandaloneConsole.Exit.QUIT,
                    console.run(reader, writer, admin, Duration.ofSeconds(3))
                );
                assertTrue(writer.toString().contains("echo"));
                assertTrue(writer.toString().contains("hello world:true"));
            }
        }
    }

    @Test
    void consoleEofAndBorrowedStreams() throws Exception {
        try (var host = StandaloneHost.builder(MeteorIdentity.of("test:console", "1.0.0"), root)
            .feature(StandaloneCommands.feature())
            .build()) {
            host.start();
            var console = host.services().require(StandaloneConsole.class);
            var closed = new java.util.concurrent.atomic.AtomicBoolean();
            var input = new StringReader("") {
                @Override
                public void close() {
                    closed.set(true);
                    super.close();
                }
            };
            assertEquals(
                StandaloneConsole.Exit.EOF,
                console.run(
                    input,
                    new StringWriter(),
                    ConsoleSource.restricted("guest", Set.of()),
                    Duration.ofSeconds(1)
                )
            );
            assertFalse(closed.get());
        }
    }
}
