package me.blueslime.meteor.examples;

import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.CompiledStatusTemplate;
import me.blueslime.meteor.placeholders.api.*;
import me.blueslime.meteor.text.api.Text;
import me.blueslime.meteor.text.compiler.TextCompiler;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;

/**
 * Consumer-owned rules and rendering policy. Meteor's generic modules do not assume PixelMOTD
 * config.
 */
public final class PixelMotdProfiles {
    /**
     * Consumer supplies a fresh, already-deduplicated aggregate only when a cluster module is
     * selected.
     */
    public record ClusterPopulation(
        int uniqueOnline,
        List<StatusSnapshot.Sample> sample
    ) {
        public ClusterPopulation {
            if (uniqueOnline < 0 || sample.size() > Math.min(uniqueOnline, 256)) {
                throw new IllegalArgumentException("Invalid cluster population");
            }
            sample = List.copyOf(sample);
            if (sample.stream().map(StatusSnapshot.Sample::id).distinct().count() != sample.size()) {
                throw new IllegalArgumentException("Duplicate cluster sample");
            }
        }
    }

    private record Profile(
        String id,
        int priority,
        StatusRules.Match match,
        CompiledStatusTemplate template,
        int maximum,
        int sampleSize
    ) {}

    private final List<Profile> profiles;
    private final StatusSnapshot fallback;
    private final Duration ttl, staleFor;
    private final String serverName;

    private PixelMotdProfiles(
        List<Profile> profiles,
        StatusSnapshot fallback,
        Duration ttl,
        Duration staleFor,
        String serverName
    ) {
        this.profiles = List.copyOf(profiles);
        this.fallback = fallback;
        this.ttl = ttl;
        this.staleFor = staleFor;
        this.serverName = serverName;
        // Validate total rule limits and expiry during config compilation, not periodic
        // publication.
        new StatusRules(
            profiles.stream()
                .map(p -> new StatusRules.Rule(p.id(), p.priority(), p.match(), fallback))
                .toList(),
            fallback,
            ttl,
            staleFor
        );
    }

    public static ConfigurationDefinition<PixelMotdProfiles> definition() {
        return new ConfigurationDefinition<>(
            ConfigurationSchema.of(),
            values -> compile(new ConfigSection(values.document()))
        );
    }

    public static PixelMotdProfiles compile(ConfigSection root) {
        String server = root.string("server-name", "Network");
        long ttl = root.longValue("cache.ttl-ms", 5000);
        long stale = root.longValue("cache.stale-ms", 10000);
        var compiler = new TextCompiler();
        var schema = ExpressionSchema.standard(
            Map.of("online", Expression.Type.NUMBER, "max", Expression.Type.NUMBER)
        );
        Set<String> placeholders = Set.of("server.name", "presence.source");
        var profiles = new ArrayList<Profile>();
        var section = root.section("profiles")
            .orElseThrow(() -> new IllegalArgumentException("Missing profiles"));
        if (section.keys().isEmpty() || section.keys().size() > 128) {
            throw new IllegalArgumentException("Profile limit");
        }
        for (String id : section.keys()) {
            var raw = section.find(ConfigPath.of(id)).orElseThrow();
            if (!(raw instanceof me.blueslime.meteor.serialization.api.DataValue.ObjectValue object)) {
                throw new IllegalArgumentException("Profile must be an object: " + id);
            }
            var profile = new ConfigSection(object);
            int protocol = profile.integer("protocol", 767);
            OptionalInt matchProtocol = profile.contains("match.protocol")
                ? OptionalInt.of(profile.integer("match.protocol", 0))
                : OptionalInt.empty();
            Optional<StatusRules.ProtocolRange> matchRange = profile.contains("match.protocol-min")
                || profile.contains("match.protocol-max")
                    ? Optional.of(
                        new StatusRules.ProtocolRange(
                            profile.integer("match.protocol-min", 0),
                            profile.integer(
                                "match.protocol-max",
                                Integer.MAX_VALUE
                            )
                        )
                    )
                    : Optional.empty();
            Optional<String> host = Optional.ofNullable(profile.string("match.host", null));
            Optional<Locale> locale = Optional.ofNullable(profile.string("match.locale", null))
                .map(Locale::forLanguageTag);
            int max = profile.integer("max", 100), sample = profile.integer("sample", 0);
            if (max < 0 || sample < 0 || sample > 256) {
                throw new IllegalArgumentException("Invalid player presentation: " + id);
            }
            var icon = Optional.ofNullable(profile.string("icon-data-uri", null))
                .map(StatusSnapshot.Icon::new);
            var template = new CompiledStatusTemplate(
                compiler.compile(
                    profile.string("motd", "&a${server.name}"),
                    schema,
                    placeholders
                ),
                compiler.compile(
                    profile.string("version", "Meteor v4"),
                    schema,
                    placeholders
                ),
                protocol,
                icon
            );
            profiles.add(
                new Profile(
                    id,
                    profile.integer("priority", 0),
                    new StatusRules.Match(host, matchProtocol, locale, matchRange),
                    template,
                    max,
                    sample
                )
            );
        }
        var fallback = new StatusSnapshot(
            Text.plain(root.string("fallback", "Service temporarily unavailable")),
            new StatusSnapshot.Version("Meteor v4", 767),
            Optional.empty(),
            Optional.empty()
        );
        return new PixelMotdProfiles(
            profiles,
            fallback,
            Duration.ofMillis(ttl),
            Duration.ofMillis(stale),
            server
        );
    }

    /**
     * Compose one detached local roster and one cluster snapshot. Fresh known zero stays zero. With
     * no fresh cluster node, use local rather than adding two overlapping populations.
     */
    public StatusRules render(PlayerDirectory.View local, Optional<ClusterPopulation> cluster) {
        boolean distributed = cluster.isPresent();
        int online = distributed ? cluster.orElseThrow().uniqueOnline() : local.players().size();
        int sampleSize = profiles.stream().mapToInt(Profile::sampleSize).max().orElse(0);
        List<StatusSnapshot.Sample> sample = sampleSize == 0
            ? List.of()
            : distributed
                ? cluster.orElseThrow().sample().stream()
                    .sorted(Comparator.comparing(v -> v.id().value()))
                    .limit(sampleSize)
                    .toList()
                : local.players().values().stream()
                    .sorted(Comparator.comparing(p -> p.id().value()))
                    .limit(sampleSize)
                    .map(p -> new StatusSnapshot.Sample(p.id(), p.name()))
                    .toList();
        PlaceholderLookup cache = (key, ctx) -> switch (key) {
        case "server.name" -> Optional.of(serverName);
        case "presence.source" ->
            Optional.of(distributed ? "network" : "local");
        default -> Optional.empty();
        };
        // Compile once. Render only on the refresh lane, not as part of a server list request.
        var runtime = ExpressionRuntime.standard();
        var variables = Expression.Value.of(BigDecimal.valueOf(online));
        var rules = new ArrayList<StatusRules.Rule>(profiles.size());
        for (var p : profiles) {
            var players = new StatusSnapshot.Players(
                online,
                p.maximum(),
                sample.subList(0, Math.min(p.sampleSize(), sample.size()))
            );
            var status = p.template()
                .render(
                    cache,
                    PlaceholderContext.empty(),
                    runtime,
                    Map.of(
                        "online",
                        variables,
                        "max",
                        Expression.Value.of(BigDecimal.valueOf(p.maximum()))
                    ),
                    Optional.of(players)
                );
            rules.add(new StatusRules.Rule(p.id(), p.priority(), p.match(), status));
        }
        return new StatusRules(rules, fallback, ttl, staleFor);
    }
}
