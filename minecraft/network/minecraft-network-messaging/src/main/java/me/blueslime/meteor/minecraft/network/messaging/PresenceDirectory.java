package me.blueslime.meteor.minecraft.network.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;

/**
 * Receiver-side monotonic leases and immutable aggregate snapshots. Ping only reads a volatile
 * view.
 */
public final class PresenceDirectory {
    public enum State {
        FRESH,
        STALE,
        OFFLINE,
        UNKNOWN
    }

    public enum Coverage {
        UNKNOWN,
        PARTIAL,
        COMPLETE
    }

    public record NodeView(
        PresenceHeartbeat heartbeat,
        State state
    ) {}

    public record PlayerView(
        PresenceHeartbeat.PlayerPresence selected,
        NamespacedKey node,
        boolean conflictingServer
    ) {}

    public record View(
        long revision,
        Map<NamespacedKey, NodeView> nodes,
        Map<PlayerId, PlayerView> players,
        Map<ServerId, Integer> backendCounts,
        Map<ServerId, BackendDirectory.Health> backendHealth,
        long freshCount
    ) {
        public View {
            nodes = Map.copyOf(nodes);
            players = Map.copyOf(players);
            backendCounts = Map.copyOf(backendCounts);
            backendHealth = Map.copyOf(backendHealth);
        }

        public int uniqueOnline() {
            return players.size();
        }

        public long freshNodes() {
            return freshCount;
        }

        /** Unknown differs from a known zero-player cluster. */
        public int onlineOrLocal(int local) {
            if (local < 0) {
                throw new IllegalArgumentException("Negative local count");
            }
            return freshNodes() == 0 ? local : uniqueOnline();
        }

        /**
         * Exact union of live local IDs and fresh remote observations. Does not count stale remote
         * players.
         */
        public int onlineIncludingLocal(Set<PlayerId> local) {
            Objects.requireNonNull(local);
            int count = uniqueOnline();
            for (var id : local) {
                if (!players.containsKey(id)) {
                    count++;
                }
            }
            return count;
        }

        public Coverage coverage(Set<NamespacedKey> expectedNodes) {
            Objects.requireNonNull(expectedNodes);
            var expected = expectedNodes.isEmpty() ? nodes.keySet() : expectedNodes;
            if (expected.isEmpty()) {
                return Coverage.UNKNOWN;
            }
            boolean known = false, missing = false;
            for (var node : expected) {
                var view = nodes.get(node);
                if (view != null
                    && (view.state() == State.FRESH || view.state() == State.OFFLINE)) {
                    known = true;
                } else {
                    missing = true;
                }
            }
            return !known ? Coverage.UNKNOWN : missing ? Coverage.PARTIAL : Coverage.COMPLETE;
        }
    }

    private record Received(
        PresenceHeartbeat beat,
        long received
    ) {}

    private static final class Assembly {
        final PresenceHeartbeat header;
        final int count;
        final long received;
        final Map<Integer, PresenceHeartbeat> fragments = new HashMap<>();
        int players, backends;

        Assembly(PresenceFrame frame, long received) {
            header = frame.fragment();
            count = frame.parts();
            this.received = received;
        }

        boolean matches(PresenceFrame frame) {
            var b = frame.fragment();
            return count == frame.parts()
                && header.incarnation().equals(b.incarnation())
                && header.startedMillis() == b.startedMillis()
                && header.fencingEpoch() == b.fencingEpoch()
                && header.sequence() == b.sequence()
                && header.role() == b.role()
                && header.lease().equals(b.lease());
        }
    }

    private final int maxNodes, maxPlayers;
    private final long grace, retention;
    private final LongSupplier nano;
    private final Map<NamespacedKey, Received> records = new HashMap<>();

    // Bounded persistent-in-process generation watermarks are not removed with presence leases.
    private record Fence(
        long epoch,
        UUID incarnation
    ) {}

    private final Map<NamespacedKey, Fence> fences = new HashMap<>();
    private final Map<NamespacedKey, Assembly> assemblies = new HashMap<>();
    private int pendingPlayers, pendingBackends, pendingParts;
    private volatile View current = new View(0, Map.of(), Map.of(), Map.of(), Map.of(), 0);

    public PresenceDirectory(
        int maxNodes,
        int maxPlayers,
        Duration staleGrace,
        Duration retention
    ) {
        this(maxNodes, maxPlayers, staleGrace, retention, System::nanoTime);
    }

    public PresenceDirectory(
        int maxNodes,
        int maxPlayers,
        Duration staleGrace,
        Duration retention,
        LongSupplier clock
    ) {
        if (maxNodes < 1
            || maxPlayers < 1
            || staleGrace.isNegative()
            || staleGrace.compareTo(Duration.ofMinutes(5)) > 0
            || retention.compareTo(Duration.ofMinutes(12)) < 0
            || retention.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("Invalid presence limits");
        }
        this.maxNodes = maxNodes;
        this.maxPlayers = maxPlayers;
        grace = staleGrace.toNanos();
        this.retention = retention.toNanos();
        nano = Objects.requireNonNull(clock);
    }

    /**
     * Returns the most recently published immutable presence view.
     */
    public View snapshot() {
        return current;
    }

    /**
     * Validate route identity and ordering before committing. Old generations are fenced by startup
     * timestamp and UUID.
     */
    public synchronized boolean receive(NamespacedKey sender, PresenceHeartbeat beat) {
        return receive(sender, beat, Duration.ZERO);
    }

    /**
     * The observed wire age reduces the remaining lease. Delayed delivery cannot renew a full
     * lease.
     */
    public synchronized boolean receive(
        NamespacedKey sender,
        PresenceHeartbeat beat,
        Duration age
    ) {
        Objects.requireNonNull(age);
        if (age.isNegative() || age.compareTo(beat.lease()) >= 0) {
            return false;
        }
        if (!beat.node().equals(sender) || beat.players().size() > maxPlayers) {
            return false;
        }
        long now = nano.getAsLong();
        expire(now);
        if (!observeFence(sender, beat)) {
            return false;
        }
        boolean accepted = commit(sender, beat, now, now - age.toNanos());
        if (accepted) {
            var pending = assemblies.get(sender);
            if (pending != null && compare(beat, pending.header) >= 0) {
                removeAssembly(sender, pending);
            }
        } else if (records.get(sender) != null
            && state(records.get(sender), now) == State.UNKNOWN) {
            rebuild(now);
        }
        return accepted;
    }

    /**
     * Out-of-order, duplicated and delayed parts are permitted, but only a complete snapshot may
     * become visible.
     */
    public synchronized boolean receive(NamespacedKey sender, PresenceFrame frame, Duration age) {
        Objects.requireNonNull(age);
        var fragment = frame.fragment();
        if (!fragment.node().equals(sender)
            || age.isNegative()
            || age.compareTo(fragment.lease()) >= 0
            || fragment.players().size() > maxPlayers) {
            return false;
        }
        long now = nano.getAsLong();
        expire(now);
        if (!observeFence(sender, fragment)) {
            return false;
        }
        var prior = records.get(sender);
        if (prior != null && !newer(fragment, prior.beat)) {
            return false;
        }
        // A newer authoritative incarnation invalidates prior live data even while its
        // replacement snapshot is assembling. Never report the old incarnation fresh.
        if (prior != null && fragment.fencingEpoch() > prior.beat.fencingEpoch()) {
            rebuild(now);
        }
        var assembly = assemblies.get(sender);
        if (assembly != null) {
            int order = compare(fragment, assembly.header);
            if (order < 0) {
                return false;
            }
            if (order > 0) {
                removeAssembly(sender, assembly);
                assembly = null;
            } else if (!assembly.matches(frame)) {
                removeAssembly(sender, assembly);
                return false;
            }
        }
        if (assembly == null) {
            if (assemblies.size() >= maxNodes
                || !records.containsKey(sender)
                    && records.size() + pendingOnlyNodes() >= maxNodes) {
                return false;
            }
            assembly = new Assembly(frame, now - age.toNanos());
            assemblies.put(sender, assembly);
        }
        var duplicate = assembly.fragments.get(frame.part());
        if (duplicate != null) {
            if (!duplicate.equals(fragment)) {
                removeAssembly(sender, assembly);
                return false;
            }
            return true;
        }
        if ((long) pendingPlayers + fragment.players().size() > maxPlayers
            || (long) pendingBackends + fragment.backends().size() > Math.min(100_000L, maxNodes * 4096L)
            || (long) pendingParts + 1 > Math.max(1024L, maxPlayers + 2L * maxNodes)
            || (long) assembly.players + fragment.players().size() > Math.min(maxPlayers, 20000)
            || (long) assembly.backends + fragment.backends().size() > 4096) {
            removeAssembly(sender, assembly);
            return false;
        }
        assembly.fragments.put(frame.part(), fragment);
        assembly.players += fragment.players().size();
        assembly.backends += fragment.backends().size();
        pendingPlayers += fragment.players().size();
        pendingBackends += fragment.backends().size();
        pendingParts++;
        if (assembly.fragments.size() != assembly.count) {
            return true;
        }
        removeAssembly(sender, assembly);
        if (now - assembly.received >= fragment.lease().toNanos()) {
            return false;
        }
        var players = new ArrayList<PresenceHeartbeat.PlayerPresence>(assembly.players);
        var backends = new ArrayList<PresenceHeartbeat.BackendPresence>(assembly.backends);
        for (int part = 0; part < assembly.count; part++) {
            var piece = assembly.fragments.get(part);
            players.addAll(piece.players());
            backends.addAll(piece.backends());
        }
        try {
            return commit(
                sender,
                new PresenceHeartbeat(
                    fragment.node(),
                    fragment.incarnation(),
                    fragment.startedMillis(),
                    fragment.sequence(),
                    fragment.role(),
                    true,
                    fragment.lease(),
                    players,
                    backends,
                    fragment.fencingEpoch()
                ),
                now,
                assembly.received
            );
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private long pendingOnlyNodes() {
        return assemblies.keySet().stream().filter(node -> !records.containsKey(node)).count();
    }

    private void removeAssembly(NamespacedKey sender, Assembly assembly) {
        if (assemblies.remove(sender, assembly)) {
            pendingPlayers -= assembly.players;
            pendingBackends -= assembly.backends;
            pendingParts -= assembly.fragments.size();
        }
    }

    private boolean observeFence(NamespacedKey sender, PresenceHeartbeat beat) {
        var prior = fences.get(sender);
        if (beat.fencingEpoch() == 0) {
            return prior == null;
        }
        if (prior != null) {
            if (beat.fencingEpoch() < prior.epoch()
                || beat.fencingEpoch() == prior.epoch()
                    && !beat.incarnation().equals(prior.incarnation())) {
                return false;
            }
            if (beat.fencingEpoch() == prior.epoch()) {
                return true;
            }
        } else if (fences.size() >= maxNodes) {
            return false;
        }
        fences.put(sender, new Fence(beat.fencingEpoch(), beat.incarnation()));
        return true;
    }

    private static int generation(PresenceHeartbeat a, PresenceHeartbeat b) {
        if (a.fencingEpoch() > 0 || b.fencingEpoch() > 0) {
            return Long.compare(a.fencingEpoch(), b.fencingEpoch());
        }
        int order = Long.compare(a.startedMillis(), b.startedMillis());
        return order != 0 ? order : a.incarnation().compareTo(b.incarnation());
    }

    private static int compare(PresenceHeartbeat a, PresenceHeartbeat b) {
        int order = generation(a, b);
        return order != 0 ? order : Long.compare(a.sequence(), b.sequence());
    }

    private static boolean newer(PresenceHeartbeat beat, PresenceHeartbeat prior) {
        int order = generation(beat, prior);
        return order > 0
            || order == 0
                && beat.sequence() > prior.sequence()
                && (prior.online() || !beat.online());
    }

    private boolean commit(
        NamespacedKey sender,
        PresenceHeartbeat beat,
        long now,
        long receivedAt
    ) {
        var old = records.get(sender);
        if (old != null && !newer(beat, old.beat)) {
            return false;
        }
        if (old == null && records.size() >= maxNodes) {
            return false;
        }
        long total = beat.players().size();
        for (var e : records.entrySet()) {
            if (!e.getKey().equals(sender)) {
                total += e.getValue().beat.players().size();
            }
        }
        if (total > maxPlayers) {
            return false;
        }
        records.put(sender, new Received(beat, receivedAt));
        rebuild(now);
        return true;
    }

    public synchronized void sweep() {
        long now = nano.getAsLong();
        expire(now);
        rebuild(now);
    }

    private void expire(long now) {
        var pending = assemblies.entrySet().iterator();
        while (pending.hasNext()) {
            var assembly = pending.next().getValue();
            if (now - assembly.received >= assembly.header.lease().toNanos()) {
                pendingPlayers -= assembly.players;
                pendingBackends -= assembly.backends;
                pendingParts -= assembly.fragments.size();
                pending.remove();
            }
        }
        records.entrySet().removeIf(e -> now - e.getValue().received >= retention);
        records.replaceAll(
            (node, r) -> {
                var p = r.beat;
                if (state(r, now) != State.UNKNOWN
                    || p.players().isEmpty() && p.backends().isEmpty()) {
                    return r;
                }
                return new Received(
                    new PresenceHeartbeat(
                        p.node(),
                        p.incarnation(),
                        p.startedMillis(),
                        p.sequence(),
                        p.role(),
                        p.online(),
                        p.lease(),
                        List.of(),
                        List.of(),
                        p.fencingEpoch()
                    ),
                    r.received
                );
            }
        );
    }

    private State state(Received r, long now) {
        var fence = fences.get(r.beat.node());
        if (fence != null && r.beat.fencingEpoch() < fence.epoch()) {
            return State.UNKNOWN;
        }
        if (!r.beat.online()) {
            return State.OFFLINE;
        }
        long age = now - r.received, lease = r.beat.lease().toNanos();
        return age < lease ? State.FRESH : age < lease + grace ? State.STALE : State.UNKNOWN;
    }

    private record Candidate(
        PresenceHeartbeat.PlayerPresence player,
        NamespacedKey node,
        long received,
        PresenceHeartbeat.Role role
    ) {}

    private void rebuild(long now) {
        var nodes = new HashMap<NamespacedKey, NodeView>();
        var winners = new HashMap<PlayerId, Candidate>();
        var conflicts = new HashSet<PlayerId>();
        var health = new HashMap<ServerId, BackendDirectory.Health>();
        var healthTime = new HashMap<ServerId, Long>();
        for (var entry : records.entrySet()) {
            var r = entry.getValue();
            var status = state(r, now);
            nodes.put(entry.getKey(), new NodeView(r.beat, status));
            if (status != State.FRESH) {
                continue;
            }
            for (var p : r.beat.players()) {
                var next = new Candidate(p, entry.getKey(), r.received, r.beat.role());
                var old = winners.get(p.id());
                if (old != null && !old.player.server().equals(p.server())) {
                    conflicts.add(p.id());
                }
                if (old == null || better(next, old, now)) {
                    winners.put(p.id(), next);
                }
            }
            for (var b : r.beat.backends()) {
                var prior = healthTime.get(b.id());
                if (prior == null || now - r.received < now - prior) {
                    healthTime.put(b.id(), r.received);
                    health.put(b.id(), b.health());
                } else if (r.received == prior && health.get(b.id()) != b.health()) {
                    health.put(b.id(), BackendDirectory.Health.UNKNOWN);
                }
            }
        }
        var players = new HashMap<PlayerId, PlayerView>();
        var counts = new HashMap<ServerId, Integer>();
        winners.forEach(
            (id, c) -> {
                players.put(id, new PlayerView(c.player, c.node, conflicts.contains(id)));
                c.player.server().ifPresent(s -> counts.merge(s, 1, Integer::sum));
            }
        );
        var prior = current;
        if (!nodes.equals(prior.nodes)
            || !players.equals(prior.players)
            || !counts.equals(prior.backendCounts)
            || !health.equals(prior.backendHealth)) {
            current = new View(
                Math.incrementExact(prior.revision),
                nodes,
                players,
                counts,
                health,
                nodes.values().stream().filter(n -> n.state() == State.FRESH).count()
            );
        }
    }

    private static boolean better(Candidate a, Candidate b, long now) {
        if (a.player.server().isPresent() != b.player.server().isPresent()) {
            return a.player.server().isPresent();
        }
        long ageA = now - a.received, ageB = now - b.received;
        if (ageA != ageB) {
            return ageA < ageB;
        }
        if (a.role != b.role) {
            return a.role == PresenceHeartbeat.Role.BACKEND;
        }
        return a.node.compareTo(b.node) < 0;
    }
}
