package me.blueslime.meteor.minecraft.status.api;

import java.time.Duration;
import java.util.*;

public record StatusRules(
    List<Rule> rules,
    StatusSnapshot fallback,
    Duration ttl,
    Duration staleFor
) {
    public record ProtocolRange(
        int minimum,
        int maximum
    ) {
        public ProtocolRange {
            if (minimum < 0 || maximum < minimum) {
                throw new IllegalArgumentException("Invalid protocol range");
            }
        }

        public boolean matches(OptionalInt protocol) {
            return protocol.isPresent()
                && protocol.getAsInt() >= minimum
                && protocol.getAsInt() <= maximum;
        }
    }

    /**
     * Exact host, explicit subdomain wildcard (*.example.test), and mutually exclusive protocol or
     * range.
     */
    public record Match(
        Optional<String> host,
        OptionalInt protocol,
        Optional<Locale> locale,
        Optional<ProtocolRange> protocolRange
    ) {
        public Match(Optional<String> host, OptionalInt protocol, Optional<Locale> locale) {
            this(host, protocol, locale, Optional.empty());
        }

        public Match {
            host = host.map(StatusRequest::normalize);
            Objects.requireNonNull(protocol);
            Objects.requireNonNull(locale);
            Objects.requireNonNull(protocolRange);
            if (protocol.isPresent() && protocolRange.isPresent()) {
                throw new IllegalArgumentException("Choose an exact protocol or a protocol range");
            }
            host.ifPresent(
                value -> {
                    if (value.isBlank()
                        || value.startsWith("*.") && value.length() <= 2
                        || value.indexOf('*', value.startsWith("*.") ? 1 : 0) >= 0) {
                        throw new IllegalArgumentException("Invalid host or subdomain pattern");
                    }
                }
            );
        }

        public Optional<String> indexedHost() {
            return host.filter(value -> !value.startsWith("*."));
        }

        public boolean hostMatches(String requestHost) {
            if (host.isEmpty()) {
                return true;
            }
            String value = host.orElseThrow();
            if (!value.startsWith("*.")) {
                return value.equals(requestHost);
            }
            // No regex, no DNS lookup. Require at least one nonempty label before the suffix.
            int suffixLength = value.length() - 1;
            int start = requestHost.length() - suffixLength;
            return start > 0 && requestHost.regionMatches(start, value, 1, suffixLength);
        }

        public boolean matches(StatusRequest request) {
            return hostMatches(request.host()) && matchesContext(request);
        }

        /** Router has already matched host via its prepared exact-host index. */
        public boolean matchesContext(StatusRequest request) {
            return (protocol.isEmpty() || protocol.equals(request.protocol()))
                && (protocolRange.isEmpty()
                    || protocolRange.orElseThrow().matches(request.protocol()))
                && (locale.isEmpty() || locale.equals(request.locale()));
        }
    }

    public record Rule(
        String id,
        int priority,
        Match match,
        StatusSnapshot status
    ) {
        public Rule {
            if (Objects.requireNonNull(id).isBlank()) {
                throw new IllegalArgumentException("Rule id");
            }
            Objects.requireNonNull(match);
            Objects.requireNonNull(status);
        }
    }

    public StatusRules {
        rules = List.copyOf(rules);
        Objects.requireNonNull(fallback);
        Objects.requireNonNull(ttl);
        Objects.requireNonNull(staleFor);
        if (rules.size() > 128
            || ttl.isZero()
            || ttl.isNegative()
            || staleFor.isNegative()
            || ttl.plus(staleFor).compareTo(Duration.ofDays(30)) > 0
            || rules.stream().map(Rule::id).distinct().count() != rules.size()) {
            throw new IllegalArgumentException("Invalid rules/caching policy");
        }
    }
}
