package me.blueslime.meteor.minecraft.status.runtime;

import me.blueslime.meteor.minecraft.status.api.*;
import java.util.*;
import java.util.function.LongSupplier;

/** Prepares variants before one atomic generation swap. Select is cached and does no IO. */
public final class StatusRouter<T> implements AutoCloseable {
    public enum Freshness {
        FRESH,
        STALE,
        FALLBACK
    }

    public record Selection<T>(
        PreparedStatus<T> status,
        Freshness freshness
    ) {}

    private record Route<T>(
        StatusRules.Match match,
        Optional<PreparedStatus<T>> status
    ) {}

    private record Generation<T>(
        long published,
        long ttl,
        long lifetime,
        Map<String, List<Route<T>>> byHost,
        List<Route<T>> common,
        Optional<PreparedStatus<T>> fallback
    ) {}

    private final PreparedStatus.Compiler<T> compiler;
    private final LongSupplier clock;
    private volatile Generation<T> generation;
    private boolean closed;
    private long sequence;

    public StatusRouter(PreparedStatus.Compiler<T> compiler) {
        this(compiler, System::nanoTime);
    }

    public StatusRouter(PreparedStatus.Compiler<T> compiler, LongSupplier clock) {
        this.compiler = Objects.requireNonNull(compiler);
        this.clock = Objects.requireNonNull(clock);
    }

    public boolean replace(StatusRules rules) throws Exception {
        Objects.requireNonNull(rules);
        long ticket;
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("Status router closed");
            }
            ticket = ++sequence;
        }

        var prepared = new ArrayList<Route<T>>();
        var hosts = new HashSet<String>();
        // Equal snapshots reuse immutable native presentations when multiple rules select the same
        // profile.
        // Do not share mutable SDK ping objects: compiler results must already be immutable
        // snapshots.
        var variants = new HashMap<StatusSnapshot, PreparedStatus<T>>();
        for (var rule : rules.rules().stream()
            .sorted(
                Comparator.comparingInt(StatusRules.Rule::priority)
                    .reversed()
                    .thenComparing(StatusRules.Rule::id)
            )
            .toList()) {
            var status = prepare(rule.status(), variants);
            rule.match().indexedHost().ifPresent(hosts::add);
            prepared.add(new Route<>(rule.match(), Optional.of(status)));
        }
        var fallback = prepare(rules.fallback(), variants);
        // Tiny sets are cheaper as a short linear walk. For larger sets index exact hosts
        // and include wildcard routes in each list preserving exact precedence.
        boolean indexed = prepared.size() > 4;
        var common = indexed
            ? prepared.stream()
                .filter(route -> route.match().indexedHost().isEmpty())
                .toList()
            : List.copyOf(prepared);
        var byHost = new HashMap<String, List<Route<T>>>();
        if (indexed) {
            for (String host : hosts) {
                byHost.put(
                    host,
                    prepared.stream().filter(r -> r.match().hostMatches(host)).toList()
                );
            }
        }

        synchronized (this) {
            if (closed || ticket != sequence) {
                return false;
            }
            generation = new Generation<>(
                clock.getAsLong(),
                rules.ttl().toNanos(),
                rules.ttl().plus(rules.staleFor()).toNanos(),
                Map.copyOf(byHost),
                common,
                Optional.of(fallback)
            );
            return true;
        }
    }

    private PreparedStatus<T> prepare(
        StatusSnapshot snapshot,
        Map<StatusSnapshot, PreparedStatus<T>> variants
    )
        throws Exception {
        var result = variants.get(snapshot);
        if (result == null) {
            result = new PreparedStatus<>(snapshot, compiler.prepare(snapshot));
            variants.put(snapshot, result);
        }
        return result;
    }

    /** Cached Optional as well as native presentation. No per-ping wrapper allocation. */
    public Optional<PreparedStatus<T>> select(StatusRequest request) {
        Objects.requireNonNull(request);
        var current = generation;
        return current == null
            ? Optional.empty()
            : select(current, request, clock.getAsLong() - current.published());
    }

    private Optional<PreparedStatus<T>> select(
        Generation<T> current,
        StatusRequest request,
        long elapsed
    ) {
        if (elapsed < current.lifetime()) {
            var indexed = current.byHost().isEmpty() ? null : current.byHost().get(request.host());
            var routes = indexed == null ? current.common() : indexed;
            // Indexed host selection still applies protocol/locale and deterministic priorities.
            for (int i = 0, length = routes.size(); i < length; i++) {
                var route = routes.get(i);
                if (indexed != null
                    ? route.match().matchesContext(request)
                    : route.match().matches(request)) {
                    return route.status();
                }
            }
        }
        return current.fallback();
    }

    /**
     * Optional diagnostic path for stale/fallback observability. Ordinary ping need not allocate
     * Selection.
     */
    public Optional<Selection<T>> selectDetailed(StatusRequest request) {
        Objects.requireNonNull(request);
        var current = generation;
        if (current == null) {
            return Optional.empty();
        }
        long elapsed = clock.getAsLong() - current.published();
        if (elapsed < current.lifetime()) {
            var indexed = current.byHost().isEmpty() ? null : current.byHost().get(request.host());
            var routes = indexed == null ? current.common() : indexed;
            for (int i = 0, length = routes.size(); i < length; i++) {
                var route = routes.get(i);
                if (indexed != null
                    ? route.match().matchesContext(request)
                    : route.match().matches(request)) {
                    return Optional.of(
                        new Selection<>(
                            route.status().orElseThrow(),
                            elapsed < current.ttl() ? Freshness.FRESH : Freshness.STALE
                        )
                    );
                }
            }
        }
        return Optional.of(new Selection<>(current.fallback().orElseThrow(), Freshness.FALLBACK));
    }

    @Override
    public synchronized void close() {
        closed = true;
        generation = null;
    }
}
