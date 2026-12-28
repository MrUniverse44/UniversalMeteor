package me.blueslime.meteor.standalone.commands;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Borrowed input/output console bridge. It never exits the process or owns host resources. */
public final class StandaloneConsole {
    public enum Exit {
        EOF,
        QUIT
    }

    private final CommandService commands;
    private final PlatformScheduler scheduler;

    StandaloneConsole(CommandService commands, PlatformScheduler scheduler) {
        this.commands = commands;
        this.scheduler = scheduler;
    }

    public CompletionStage<CommandResult> dispatch(ConsoleSource source, String line) {
        return commands.dispatch(source, line);
    }

    public List<CommandSuggestion> suggest(ConsoleSource source, String line) {
        return commands.suggest(source, line);
    }

    /**
     * Run from a host control caller, not a scheduler callback. :quit returns to the caller, who
     * owns host shutdown. :complete prints neutral completion candidates. Command timeout does not
     * cancel or duplicate accepted work.
     */
    public Exit run(Reader reader, Writer writer, ConsoleSource source, Duration commandTimeout)
        throws IOException, InterruptedException {
        Objects.requireNonNull(reader);
        Objects.requireNonNull(writer);
        Objects.requireNonNull(source);
        Objects.requireNonNull(commandTimeout);
        if (commandTimeout.isNegative() || commandTimeout.isZero()) {
            throw new IllegalArgumentException("Positive console timeout required");
        }
        long nanos = commandTimeout.toNanos();
        if (scheduler.isOn(ExecutionTarget.global()) || scheduler.isOn(ExecutionTarget.async())) {
            throw new IllegalStateException("Console loop must run outside scheduler callbacks");
        }
        var input = reader instanceof BufferedReader buffered ? buffered : new BufferedReader(reader);
        for (String line; (line = input.readLine()) != null;) {
            if (line.isBlank()) {
                continue;
            }
            if (line.strip().equals(":quit")) {
                return Exit.QUIT;
            }
            if (line.strip().equals(":help")) {
                write(
                    writer,
                    "Enter a command; :complete <prefix> for suggestions; :quit to return."
                );
                continue;
            }
            if (line.startsWith(":complete ")) {
                var values = suggest(source, line.substring(":complete ".length()));
                write(
                    writer,
                    String.join(
                        " ",
                        values.stream().map(CommandSuggestion::replacement).toList()
                    )
                );
                continue;
            }
            try {
                var result = dispatch(source, line)
                    .toCompletableFuture()
                    .get(nanos, TimeUnit.NANOSECONDS);
                for (var message : result.messages()) {
                    write(writer, message);
                }
                if (!result.usage().isEmpty()) {
                    write(writer, "Usage: " + result.usage());
                }
                if (result.messages().isEmpty() && result.usage().isEmpty()) {
                    write(writer, result.status().name());
                }
            } catch (TimeoutException ex) {
                write(writer, "Command still running (console wait expired).");
            } catch (ExecutionException ex) {
                write(writer, "Command failed; see host diagnostics.");
            }
        }
        return Exit.EOF;
    }

    private static void write(Writer out, String line) throws IOException {
        out.write(line);
        out.write(System.lineSeparator());
        out.flush();
    }
}
