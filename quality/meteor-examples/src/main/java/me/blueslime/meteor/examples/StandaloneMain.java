package me.blueslime.meteor.examples;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.extensions.runtime.OperationReport;
import me.blueslime.meteor.standalone.commands.*;
import me.blueslime.meteor.standalone.core.*;
import me.blueslime.meteor.standalone.extensions.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/**
 * Runnable host composition. Explicit local administrator. No remote listener and no automatic JAR
 * loading.
 */
public final class StandaloneMain {
    private static final ArgumentKey<String> ID = ArgumentKey.of("id", String.class);
    private static final ArgumentKey<String> JAR = ArgumentKey.of("jar", String.class);
    private static final ArgumentKey<String> TEXT = ArgumentKey.of("text", String.class);
    private static final ArgumentKey<Boolean> CASCADE = ArgumentKey.of("cascade", Boolean.class);

    public static void main(String[] args) throws Exception {
        if (args.length < 1 || args.length > 2) {
            throw new IllegalArgumentException("Expected data directory [--smoke]");
        }
        Path root = Path.of(args[0]);
        boolean smoke = args.length == 2 && args[1].equals("--smoke");
        if (args.length == 2 && !smoke) {
            throw new IllegalArgumentException("Unknown option");
        }
        try (var host = StandaloneHost.builder(MeteorIdentity.of("meteor:standalone-demo", "4.0.0"), root)
            .feature(StandaloneCommands.feature())
            .feature(StandaloneExtensions.feature(StandaloneCommands.ID))
            .build()) {
            host.start();
            var context = host.context();
            var commands = host.services().require(CommandService.class);
            var console = host.services().require(StandaloneConsole.class);
            var extensions = host.services().require(StandaloneExtensionManager.class);
            try (var scope = commands.openScope(NamespacedKey.parse("meteor:standalone-console"))) {
                scope.register(
                    new CommandDefinition(
                        NamespacedKey.parse("meteor:host"),
                        root(host, extensions)
                    )
                );
                var local = ConsoleSource.localAdministrator("local-console");
                if (smoke) {
                    var writer = new StringWriter();
                    var exit = console.run(
                        new StringReader(
                            "meteor-host status\nmeteor-host echo hello world\n:quit\n"
                        ),
                        writer,
                        local,
                        Duration.ofSeconds(5)
                    );
                    String output = writer.toString();
                    System.out.print(output);
                    if (exit != StandaloneConsole.Exit.QUIT
                        || !output.contains("RUNNING")
                        || !output.contains("hello world [virtual=true]")) {
                        throw new AssertionError(output);
                    }
                } else {
                    System.out.println("UniversalMeteor Standalone — " + context.paths().root());
                    System.out.println(
                        "Trusted local console: meteor-host status, extensions, install, update, reload, unload, echo. :help and :quit."
                    );
                    console.run(
                        new InputStreamReader(System.in, StandardCharsets.UTF_8),
                        new OutputStreamWriter(System.out, StandardCharsets.UTF_8),
                        local,
                        Duration.ofSeconds(30)
                    );
                }
            }
        }
        if (smoke) {
            System.out.println(
                "Standalone launcher: YAML bootstrap, core runtime, console, virtual execution and clean shutdown OK"
            );
        }
    }

    private static CommandNode root(StandaloneHost host, StandaloneExtensionManager extensions) {
        return CommandNode.literal("meteor-host")
            .permission("meteor.host.admin")
            .sources(CommandSource.Kind.CONSOLE)
            .description("Standalone host administration")
            .child(
                CommandNode.literal("status")
                    .executes(
                        CommandExecution.caller(),
                        c -> CommandResult.success(
                            host.state().name(),
                            "Features: " + host.featureOrder()
                        )
                    )
                    .build()
            )
            .child(
                CommandNode.literal("extensions")
                    .executes(
                        CommandExecution.caller(),
                        c -> CommandResult.success(
                            extensions.snapshots().toString()
                        )
                    )
                    .build()
            )
            .child(
                CommandNode.literal("install")
                    .executes(
                        CommandExecution.caller(),
                        c -> report(
                            extensions.install(
                                key(c),
                                Path.of(c.argument(JAR))
                            )
                        ),
                        Argument.required(ID, ArgumentTypes.STRING),
                        Argument.required(JAR, ArgumentTypes.STRING)
                    )
                    .build()
            )
            .child(
                CommandNode.literal("update")
                    .executes(
                        CommandExecution.caller(),
                        c -> report(
                            extensions.update(
                                key(c),
                                Path.of(c.argument(JAR))
                            )
                        ),
                        Argument.required(ID, ArgumentTypes.STRING),
                        Argument.required(JAR, ArgumentTypes.STRING)
                    )
                    .build()
            )
            .child(
                CommandNode.literal("reload")
                    .executes(
                        CommandExecution.caller(),
                        c -> report(extensions.reload(key(c))),
                        Argument.required(ID, ArgumentTypes.STRING)
                    )
                    .build()
            )
            .child(
                CommandNode.literal("unload")
                    .executes(
                        CommandExecution.caller(),
                        c -> report(
                            extensions.unload(
                                key(c),
                                c.optional(CASCADE).orElse(false)
                            )
                        ),
                        Argument.required(ID, ArgumentTypes.STRING),
                        Argument.optional(CASCADE, ArgumentTypes.BOOLEAN)
                    )
                    .build()
            )
            .child(
                CommandNode.literal("echo")
                    .executes(
                        CommandExecution.async(),
                        c -> CommandResult.success(
                            c.argument(TEXT)
                                + " [virtual="
                                + Thread.currentThread().isVirtual()
                                + "]"
                        ),
                        Argument.greedy(TEXT, true)
                    )
                    .build()
            )
            .build();
    }

    private static NamespacedKey key(CommandContext context) {
        return NamespacedKey.parse(context.argument(ID));
    }

    private static CommandResult report(OperationReport result) {
        return new CommandResult(
            result.successful() ? CommandStatus.SUCCESS : CommandStatus.FAILED,
            List.of(
                result.operation() + ": " + result.outcome(),
                String.join("; ", result.diagnostics())
            ),
            ""
        );
    }
}
