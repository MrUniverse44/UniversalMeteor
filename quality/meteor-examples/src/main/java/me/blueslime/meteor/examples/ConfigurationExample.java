package me.blueslime.meteor.examples;

import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.configuration.runtime.*;
import me.blueslime.meteor.configuration.yaml.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.serialization.json.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.EventBus;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.zip.ZipFile;

/** Executed against real Maven-built JARs. No Minecraft SDK or stubs. */
public final class ConfigurationExample {
    private static final NamespacedKey ID = NamespacedKey.parse("example:status");
    private static final ConfigKey<Integer> MAX = ConfigKey.defaulted("server.max-players", Codecs.INT, 100)
        .check(n -> n > 0, "max-players must be positive");
    private static final ConfigKey<List<String>> MOTDS = ConfigKey.defaulted(
        "motds",
        Codecs.list(Codecs.STRING),
        List.of("Welcome!", "Meteor v4")
    );

    record StatusSettings(
        int maxPlayers,
        List<String> motds
    ) {}

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("meteor-config-example-");
        try {
            var definition = new ConfigurationDefinition<>(
                ConfigurationSchema.of(MAX, MOTDS),
                values -> new StatusSettings(values.get(MAX), values.get(MOTDS))
            );
            Path path = directory.resolve("config.yml");
            try (var events = new EventBus();
                var executor = TaskExecutor.io("example-config", TaskLimits.of(2, 8));
                var scope = executor.openScope(ID);
                var config = new ConfigurationHandle<>(
                    ID,
                    YamlFiles.source(path),
                    definition,
                    Clock.systemUTC(),
                    events
                )) {
                var seen = new ArrayList<Long>();
                events.subscribe(ConfigurationChanged.class, ID, e -> seen.add(e.revision()));
                check(config.initialize().successful(), "Default generation");
                check(config.snapshot().value().maxPlayers() == 100, "Typed default");
                String edited = """
                    # Keep administrator comments
                    server:
                      max-players: 300
                    motds: ["Welcome!", "Second line"]
                    """;
                Files.writeString(path, edited);
                var reload = config.reloadAsync(scope).await(Duration.ofSeconds(5)).orThrow();
                check(reload.status() == ReloadResult.Status.APPLIED, "Async application");
                var good = config.snapshot();
                check(
                    good.value().maxPlayers() == 300 && good.revision() == 2,
                    "New coherent revision"
                );
                check(Files.readString(path).equals(edited), "No rewrite on reload");
                Files.writeString(path, "server: {max-players: -1}");
                check(
                    config.reload().status() == ReloadResult.Status.REJECTED,
                    "Reject invalid value"
                );
                check(config.snapshot() == good, "Last valid snapshot retained");
                var json = new JsonFormat();
                check(
                    json.decode(json.encode(good.values().document()))
                        .equals(good.values().document()),
                    "Shared serialization"
                );
                check(seen.equals(List.of(1L, 2L)), "Notifications only after applied revision");
            }
            System.out.println(
                "Configuration: generated defaults, typed async reload, preserved comments, rejected candidate, JSON round trip: OK"
            );
        } finally {
            try (var files = Files.walk(directory)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
        if (args.length == 1) {
            checkLegacy(Path.of(args[0]));
        }
    }

    static void checkLegacy(Path file) throws Exception {
        int count = 0, failures = 0;
        var yaml = new YamlFormat();
        var json = new JsonFormat();
        try (var archive = new ZipFile(file.toFile())) {
            for (var entry : Collections.list(archive.entries())) {
                String name = entry.getName();
                if (entry.isDirectory() || !name.contains("/src/main/resources/")) {
                    continue;
                }
                DocumentFormat format = name.endsWith(".yml") || name.endsWith(".yaml")
                    ? yaml
                    : name.endsWith(".json") ? json : null;
                if (format == null) {
                    continue;
                }
                count++;
                String relative = name.substring(
                    name.indexOf("/src/main/resources/")
                        + "/src/main/resources/".length()
                );
                try (var input = archive.getInputStream(entry)) {
                    byte[] bytes = input.readNBytes(8 * 1024 * 1024 + 1);
                    check(bytes.length <= 8 * 1024 * 1024, "Resource exceeds byte limit");
                    String text = StandardCharsets.UTF_8
                        .newDecoder()
                        .decode(java.nio.ByteBuffer.wrap(bytes))
                        .toString();
                    if (text.startsWith("\uFEFF")) {
                        text = text.substring(1);
                    }
                    var value = format.decode(text);
                    check(
                        value.equals(format.decode(format.encode(value))),
                        "Same-format round trip"
                    );
                    check(value.equals(json.decode(json.encode(value))), "JSON round trip");
                    check(value.equals(yaml.decode(yaml.encode(value))), "YAML round trip");
                    System.out.println("PASS " + relative);
                } catch (Exception | AssertionError ex) {
                    failures++;
                    System.out.println("REJECTED " + relative + ": " + ex.getMessage());
                }
            }
        }
        check(count > 0, "No legacy resource documents found");
        System.out.printf(
            "Legacy resource syntax/round trip: %d/%d passed%n",
            count - failures,
            count
        );
        check(failures == 0, "Some legacy resources require explicit migration");
    }

    static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
