package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.container.api.ServiceResolver;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.core.lifecycle.LifecycleException;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.extensions.api.*;
import me.blueslime.meteor.extensions.loader.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;

import static me.blueslime.meteor.extensions.runtime.OperationReport.Outcome;

/**
 * Standalone, synchronous administrative runtime. One operation at a time, no blocking on an admin
 * lock from a module callback. Host infrastructure is borrowed and never closed here. A JAR
 * (possibly multiple entrypoints) is the unit of replacement and physical retirement.
 */
public final class ExtensionRuntime implements AutoCloseable {
    private final JarExtensionLoader loader;
    private final LoadEnvironment hostEnvironment;
    private final Path dataRoot;
    private final TaskExecutor workers;
    private final TimerScheduler timers;
    private final EventBus events;
    private final ServiceResolver hostServices;
    private final RuntimeOptions options;
    private final ReentrantLock operation = new ReentrantLock();
    private final Map<NamespacedKey, Artifact> installed = new TreeMap<>();
    private final List<StagedJar> retainedArchives = new ArrayList<>();
    // Only used if an unused prepared loader fails to close. Keep ownership for retry.
    private final List<Artifact> retainedPrepared = new ArrayList<>();
    private volatile Map<NamespacedKey, ArtifactSnapshot> snapshots = Map.of();

    private record Recovery(
        NamespacedKey root,
        Map<NamespacedKey, StagedJar> originals
    ) {}

    private volatile Recovery recovery;
    private boolean closed;

    public ExtensionRuntime(
        JarExtensionLoader loader,
        LoadEnvironment environment,
        Path dataRoot,
        TaskExecutor workers,
        TimerScheduler timers,
        EventBus events,
        ServiceResolver hostServices,
        RuntimeOptions options
    )
        throws IOException {
        this.loader = Objects.requireNonNull(loader);
        this.hostEnvironment = Objects.requireNonNull(environment);
        if (environment.providers().stream()
            .anyMatch(p -> p.kind() == ClassProvider.Kind.EXTENSION)) {
            throw new IllegalArgumentException("Extension providers must be owned by this runtime");
        }
        this.dataRoot = Files.createDirectories(Objects.requireNonNull(dataRoot)).toRealPath();
        this.workers = Objects.requireNonNull(workers);
        this.timers = Objects.requireNonNull(timers);
        this.events = Objects.requireNonNull(events);
        this.hostServices = Objects.requireNonNull(hostServices);
        this.options = Objects.requireNonNull(options);
    }

    /** Immutable scalar snapshot from the most recent transition, readable inside callbacks. */
    public Map<NamespacedKey, ArtifactSnapshot> snapshots() {
        return snapshots;
    }

    /** The original update target awaiting safe recovery, if candidate cleanup was blocked. */
    public Optional<NamespacedKey> pendingRecovery() {
        var pending = recovery;
        return pending == null ? Optional.empty() : Optional.of(pending.root());
    }

    public OperationReport install(NamespacedKey id, Path incoming) {
        Objects.requireNonNull(id);
        return run("install", id, messages -> installBatch(Map.of(id, incoming), messages));
    }

    /** Initial server bootstrap or a set of new JARs. Resolve their graph before executing any. */
    public OperationReport installAll(Map<NamespacedKey, Path> incoming) {
        var sources = Map.copyOf(incoming);
        return run("install-all", null, messages -> installBatch(sources, messages));
    }

    private Outcome installBatch(Map<NamespacedKey, Path> incoming, List<String> messages)
        throws IOException, InterruptedException {
        requireHealthy();
        if (incoming.isEmpty()) {
            throw new IllegalArgumentException("No artifacts supplied");
        }
        var candidates = new TreeMap<NamespacedKey, Artifact>();
        try {
            for (var id : incoming.keySet()) {
                if (installed.containsKey(id)) {
                    throw new IllegalArgumentException("Artifact already installed: " + id);
                }
            }
            stageBatch(incoming, candidates);
            var catalog = new TreeMap<>(installed);
            catalog.putAll(candidates);
            validateCatalog(catalog);
            var target = active();
            target.putAll(candidates);
            var graph = new ExtensionGraph(target);
            var next = prepare(graph, candidates.keySet(), messages);
            next.forEach(installed::put);
            publish();
            if (startPrepared(graph, next, messages)) {
                return Outcome.SUCCESS;
            }
            if (!stopPrepared(graph, next, messages)) {
                return Outcome.BLOCKED;
            }
            candidates.keySet().forEach(installed::remove);
            return Outcome.FAILED;
        } finally {
            for (var candidate : candidates.values()) {
                if (!references(candidate.staged)) {
                    discard(candidate.staged, messages);
                }
            }
        }
    }

    /**
     * Stage and inspect independent archives in bounded waves, without loading extension classes.
     * Graph validation, ownership publication and native lifecycle callbacks remain on the caller.
     * Every started stage is collected before rollback, including on failure or interruption.
     */
    private void stageBatch(
        Map<NamespacedKey, Path> sources,
        Map<NamespacedKey, Artifact> candidates
    )
        throws IOException, InterruptedException {
        var entries = new ArrayList<>(new TreeMap<>(sources).entrySet());
        int parallelism = options.stagingParallelism();
        if (entries.size() == 1 || parallelism == 1) {
            for (var e : entries) {
                if (Thread.interrupted()) {
                    throw new InterruptedException("Interrupted before archive staging");
                }
                candidates.put(e.getKey(), stage(e.getKey(), e.getValue()));
            }
            return;
        }
        try (var pool = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().inheritInheritableThreadLocals(false).factory()
        )) {
            for (int offset = 0; offset < entries.size(); offset += parallelism) {
                if (Thread.interrupted()) {
                    throw new InterruptedException("Interrupted before archive staging");
                }
                var wave = entries.subList(offset, Math.min(entries.size(), offset + parallelism));
                var futures = new ArrayList<Future<StagedJar>>(wave.size());
                for (var entry : wave) {
                    futures.add(pool.submit(() -> loader.stage(entry.getValue())));
                }
                Throwable failure = null;
                InterruptedException interruption = null;
                for (int i = 0; i < wave.size(); i++) {
                    var id = wave.get(i).getKey();
                    var future = futures.get(i);
                    for (;;) {
                        try {
                            var staged = future.get();
                            candidates.put(id, new Artifact(id, staged));
                            if (staged.inspection().isLegacy()
                                || staged.inspection().extensions().isEmpty()) {
                                throw new IllegalArgumentException(
                                    "Legacy activation requires a platform compatibility bridge; modern indexed entrypoints only: "
                                        + id
                                );
                            }
                            break;
                        } catch (InterruptedException ex) {
                            if (interruption == null) {
                                interruption = ex;
                            }
                        } catch (ExecutionException ex) {
                            if (failure == null) {
                                failure = ex.getCause();
                            } else if (failure != ex.getCause()) {
                                failure.addSuppressed(ex.getCause());
                            }
                            break;
                        } catch (RuntimeException ex) {
                            if (failure == null) {
                                failure = ex;
                            } else {
                                failure.addSuppressed(ex);
                            }
                            break;
                        }
                    }
                }
                if (Thread.interrupted() && interruption == null) {
                    interruption = new InterruptedException("Interrupted during archive staging");
                }
                // The caller owns every successful stage, including stages after an earlier
                // failure.
                if (interruption != null) {
                    if (failure != null) {
                        interruption.addSuppressed(failure);
                    }
                    throw interruption;
                }
                if (failure instanceof IOException io) {
                    throw io;
                }
                if (failure instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (failure instanceof Error error) {
                    throw error;
                }
                if (failure != null) {
                    throw new IOException("Archive staging failed", failure);
                }
            }
        }
    }

    public OperationReport enable(NamespacedKey id) {
        return run(
            "enable",
            id,
            messages -> {
                requireHealthy();
                var artifact = require(id);
                if (artifact.state == ExtensionState.ACTIVE) {
                    return Outcome.SUCCESS;
                }
                if (artifact.hasLoader()) {
                    throw new IllegalArgumentException("Artifact has an unretired generation");
                }
                var target = active();
                target.put(id, artifact);
                var graph = new ExtensionGraph(target);
                var next = prepare(graph, Set.of(id), messages);
                installed.put(id, next.get(id));
                publish();
                if (startPrepared(graph, next, messages)) {
                    return Outcome.SUCCESS;
                }
                if (!stopPrepared(graph, next, messages)) {
                    return Outcome.BLOCKED;
                }
                next.get(id).state = ExtensionState.FAILED;
                return Outcome.FAILED;
            }
        );
    }

    public OperationReport reload(NamespacedKey id) {
        return replace("reload", id, null);
    }

    public OperationReport update(NamespacedKey id, Path incoming) {
        Objects.requireNonNull(incoming);
        return replace("update", id, incoming);
    }

    private OperationReport replace(String name, NamespacedKey id, Path incoming) {
        return run(
            name,
            id,
            messages -> {
                requireHealthy();
                var previous = require(id);
                if (name.equals("reload") && previous.state != ExtensionState.ACTIVE) {
                    throw new IllegalArgumentException(
                        "Reload requires active artifact; use enable"
                    );
                }
                var candidate = incoming == null ? previous : stage(id, incoming);
                try {
                    validateCatalog(changed(id, candidate));
                    for (var old : previous.descriptors()) {
                        for (var replacement : candidate.descriptors()) {
                            if (old.id().equals(replacement.id())
                                && !old.dataDirectory()
                                    .equals(replacement.dataDirectory())) {
                                throw new IllegalArgumentException(
                                    "Data directory changed for "
                                        + old.id()
                                        + "; migrate explicitly"
                                );
                            }
                        }
                    }
                    var before = active();
                    if (previous.state != ExtensionState.ACTIVE) {
                        // Validate inactive updates against currently active dependencies
                        // before recording.
                        var target = new TreeMap<>(before);
                        target.put(id, candidate);
                        var graph = new ExtensionGraph(target);
                        var test = prepare(graph, Set.of(id), messages);
                        if (!closeUnused(graph, test, messages)) {
                            return Outcome.BLOCKED;
                        }
                        candidate.state = ExtensionState.INACTIVE;
                        installed.put(id, candidate);
                        return Outcome.SUCCESS;
                    }
                    var target = new TreeMap<>(before);
                    target.put(id, candidate);
                    var oldGraph = new ExtensionGraph(before);
                    var newGraph = new ExtensionGraph(target);
                    // Protect both existing links and new optional/dependency bindings.
                    var affected = ExtensionGraph.consumers(Set.of(id), boundGraph());
                    var combined = new TreeSet<>(affected);
                    do {
                        affected = Set.copyOf(combined);
                        combined.addAll(ExtensionGraph.consumers(affected, newGraph.bindings));
                        combined.addAll(ExtensionGraph.consumers(affected, boundGraph()));
                    } while (!combined.equals(affected));
                    affected = Set.copyOf(combined);
                    ensureReloadable(affected);
                    if (!candidate.reloadable()) {
                        throw new IllegalArgumentException(
                            "Candidate requires process restart"
                        );
                    }
                    var next = prepare(newGraph, affected, messages);
                    // Preflight candidate loaders may depend on unaffected providers, never on
                    // old affected loaders.
                    if (!stopLoaded(affected, messages, false)) {
                        closeUnused(newGraph, next, messages);
                        messages.add(
                            "Old generation blocked; candidate has not started. Already stopped dependents stay inactive."
                        );
                        return Outcome.BLOCKED;
                    }
                    for (var entry : next.entrySet()) {
                        installed.put(entry.getKey(), entry.getValue());
                    }
                    publish();
                    if (startPrepared(newGraph, next, messages)) {
                        messages.add(
                            "Activated fresh generation(s): " + new TreeSet<>(affected)
                        );
                        return Outcome.SUCCESS;
                    }
                    if (!stopPrepared(newGraph, next, messages)) {
                        // Keep last-known-good bytes, but never revive providers beneath
                        // blocked candidate code.
                        var originals = new TreeMap<NamespacedKey, StagedJar>();
                        for (var key : affected) {
                            originals.put(key, before.get(key).staged);
                        }
                        recovery = new Recovery(id, Map.copyOf(originals));
                        messages.add(
                            "Candidate cleanup blocked; rollback not attempted. Retry recover("
                                + id
                                + ") after retirement."
                        );
                        return Outcome.BLOCKED;
                    }
                    // Rebind all old generations from retained bytes, never reuse
                    // instances/loaders.
                    for (var key : affected) {
                        installed.put(key, before.get(key));
                    }
                    publish();
                    Map<NamespacedKey, Artifact> rollback;
                    try {
                        rollback = prepare(oldGraph, affected, messages);
                    } catch (Exception | LinkageError failure) {
                        messages.add("Rollback preparation failed: " + diagnostic(failure));
                        return retainedPrepared.isEmpty() ? Outcome.FAILED : Outcome.BLOCKED;
                    }
                    rollback.forEach(installed::put);
                    publish();
                    if (startPrepared(oldGraph, rollback, messages)) {
                        messages.add(
                            "Last-known-good archives activated in fresh generations."
                        );
                        return Outcome.ROLLED_BACK;
                    }
                    if (!stopPrepared(oldGraph, rollback, messages)) {
                        return Outcome.BLOCKED;
                    }
                    rollback.values().forEach(a -> a.state = ExtensionState.FAILED);
                    messages.add(
                        "Rollback activation failed; affected artifacts remain inactive."
                    );
                    return Outcome.FAILED;
                } finally {
                    if (!references(candidate.staged)) {
                        discard(candidate.staged, messages);
                    }
                    if (!references(previous.staged)) {
                        discard(previous.staged, messages);
                    }
                }
            }
        );
    }

    /**
     * Retry a blocked replacement's rollback after managed work can retire. Until recovery or
     * shutdown, the runtime retains the original archives and rejects new starts.
     */
    public OperationReport recover(NamespacedKey id) {
        return run(
            "recover",
            id,
            messages -> {
                var pending = recovery;
                if (pending == null || !pending.root().equals(id)) {
                    throw new IllegalArgumentException("No pending recovery for " + id);
                }
                var selected = pending.originals().keySet();
                if (!stopLoaded(selected, messages, true)) {
                    return Outcome.BLOCKED;
                }
                var planned = active();
                var catalog = new TreeMap<>(installed);
                var displaced = new LinkedHashSet<StagedJar>();
                pending.originals()
                    .forEach(
                        (key, staged) -> {
                            var original = new Artifact(key, staged);
                            planned.put(key, original);
                            displaced.add(require(key).staged);
                            catalog.put(key, original);
                        }
                    );
                validateCatalog(catalog);
                var graph = new ExtensionGraph(planned);
                var next = prepare(graph, selected, messages);
                next.forEach(installed::put);
                publish();
                try {
                    if (startPrepared(graph, next, messages)) {
                        recovery = null;
                        messages.add("Recovered last-known-good archives in fresh generations");
                        return Outcome.SUCCESS;
                    }
                    if (!stopPrepared(graph, next, messages)) {
                        return Outcome.BLOCKED;
                    }
                    next.values().forEach(a -> a.state = ExtensionState.FAILED);
                    return Outcome.FAILED;
                } finally {
                    for (var staged : displaced) {
                        if (!references(staged)) {
                            discard(staged, messages);
                        }
                    }
                }
            }
        );
    }

    public OperationReport disable(NamespacedKey id, boolean cascade) {
        return deactivate("disable", id, cascade, false, false);
    }

    public OperationReport unload(NamespacedKey id, boolean cascade) {
        return deactivate("unload", id, cascade, false, true);
    }

    /**
     * Explicitly bypasses the declarative restart policy and requests managed cancellation. Never
     * kills arbitrary threads, skips stop hooks, or closes a still-executing loader.
     */
    public OperationReport forceDeactivate(NamespacedKey id) {
        return deactivate("force-deactivate", id, true, true, false);
    }

    private OperationReport deactivate(
        String name,
        NamespacedKey id,
        boolean cascade,
        boolean force,
        boolean unload
    ) {
        return run(
            name,
            id,
            messages -> {
                var artifact = require(id);
                if (unload && recovery != null && recovery.originals().containsKey(id)) {
                    throw new IllegalArgumentException(
                        "Artifact belongs to a pending recovery; recover or shutdown first"
                    );
                }
                var affected = ExtensionGraph.consumers(Set.of(id), boundGraph());
                if (affected.size() > 1 && !cascade) {
                    throw new IllegalArgumentException(
                        "Live consumers require cascade: " + new TreeSet<>(affected)
                    );
                }
                if (!force) {
                    ensureReloadable(affected);
                }
                if (!stopLoaded(affected, messages, force)) {
                    return Outcome.BLOCKED;
                }
                if (unload) {
                    // An inactive installed dependent may still be re-enabled later. It will be
                    // validated then.
                    installed.remove(id);
                    discard(artifact.staged, messages);
                } else {
                    artifact.state = ExtensionState.INACTIVE;
                }
                return Outcome.SUCCESS;
            }
        );
    }

    /**
     * Stop every current generation in reverse dependency order, then delete owned staged copies.
     */
    public OperationReport shutdown() {
        return run(
            "shutdown",
            null,
            messages -> {
                // Unused prepared loaders can hold provider class references. Retire them
                // first.
                if (!closeRetainedPrepared(messages)) {
                    return Outcome.BLOCKED;
                }
                if (!stopLoaded(new TreeSet<>(installed.keySet()), messages, true)) {
                    return Outcome.BLOCKED;
                }
                var archives = new ArrayList<StagedJar>(retainedArchives);
                installed.values().forEach(a -> archives.add(a.staged));
                if (recovery != null) {
                    archives.addAll(recovery.originals().values());
                }
                recovery = null;
                installed.clear();
                retainedArchives.clear();
                for (var archive : new LinkedHashSet<>(archives)) {
                    discard(archive, messages);
                }
                if (!retainedArchives.isEmpty()) {
                    return Outcome.FAILED;
                }
                closed = true;
                return Outcome.SUCCESS;
            }
        );
    }

    @Override
    public void close() {
        var report = shutdown();
        if (!report.successful()) {
            throw new IllegalStateException("Extension runtime did not retire: " + report);
        }
    }

    private interface Action {
        Outcome run(List<String> messages) throws Exception;
    }

    private OperationReport run(String operationName, NamespacedKey id, Action action) {
        if (id == null
            && !operationName.equals("shutdown")
            && !operationName.equals("install-all")) {
            throw new NullPointerException("artifact");
        }
        if (ActivationGate.inRuntimeCallback()
            || operation.isHeldByCurrentThread()
            || !operation.tryLock()) {
            return new OperationReport(
                operationName,
                id,
                Outcome.BUSY,
                List.of("Mutation already running or invoked from a managed callback")
            );
        }
        var messages = new ArrayList<String>();
        try {
            if (closed) {
                return new OperationReport(
                    operationName,
                    id,
                    operationName.equals("shutdown") ? Outcome.SUCCESS : Outcome.REJECTED,
                    List.of("Runtime closed")
                );
            }
            Outcome outcome;
            try {
                outcome = action.run(messages);
            } catch (IllegalArgumentException ex) {
                messages.add(diagnostic(ex));
                outcome = Outcome.REJECTED;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                messages.add("Interrupted: " + diagnostic(ex));
                outcome = Outcome.BLOCKED;
            } catch (Exception | LinkageError ex) {
                messages.add(diagnostic(ex));
                outcome = retainedPrepared.isEmpty() ? Outcome.FAILED : Outcome.BLOCKED;
            }
            return new OperationReport(operationName, id, outcome, messages);
        } finally {
            publish();
            operation.unlock();
        }
    }

    private void publish() {
        var next = new TreeMap<NamespacedKey, ArtifactSnapshot>();
        for (var a : installed.values()) {
            next.put(a.id, a.snapshot());
        }
        snapshots = Collections.unmodifiableMap(next);
    }

    private void requireHealthy() {
        if (recovery != null) {
            throw new IllegalArgumentException("Pending recovery: " + recovery.root());
        }
        if (!retainedPrepared.isEmpty()
            || installed.values().stream()
                .anyMatch(
                    a -> a.state == ExtensionState.BLOCKED
                        || a.hasLoader()
                            && a.state != ExtensionState.ACTIVE
                )) {
            throw new IllegalArgumentException(
                "A generation is quarantined; retire it before starting or replacing another"
            );
        }
    }

    private Artifact require(NamespacedKey id) {
        var a = installed.get(id);
        if (a == null) {
            throw new IllegalArgumentException("Unknown artifact: " + id);
        }
        return a;
    }

    private TreeMap<NamespacedKey, Artifact> changed(NamespacedKey id, Artifact candidate) {
        var next = new TreeMap<>(installed);
        next.put(id, candidate);
        return next;
    }

    private TreeMap<NamespacedKey, Artifact> active() {
        var result = new TreeMap<NamespacedKey, Artifact>();
        for (var a : installed.values()) {
            if (a.state == ExtensionState.ACTIVE) {
                result.put(a.id, a);
            }
        }
        return result;
    }

    private Map<NamespacedKey, Set<NamespacedKey>> boundGraph() {
        var result = new TreeMap<NamespacedKey, Set<NamespacedKey>>();
        for (var a : installed.values()) {
            if (a.hasLoader()) {
                result.put(a.id, a.bound);
            }
        }
        return result;
    }

    private void ensureReloadable(Set<NamespacedKey> ids) {
        for (var id : ids) {
            var artifact = require(id);
            if (artifact.hasLoader() && !artifact.reloadable()) {
                throw new IllegalArgumentException("Artifact requires restart: " + id);
            }
        }
    }

    private Artifact stage(NamespacedKey id, Path incoming) throws IOException {
        var staged = loader.stage(incoming);
        if (staged.inspection().isLegacy() || staged.inspection().extensions().isEmpty()) {
            var message = "Legacy activation requires a platform compatibility bridge; modern indexed entrypoints only";
            try {
                staged.close();
            } catch (Exception ex) {
                retain(staged);
                throw new IOException(message, ex);
            }
            throw new IllegalArgumentException(message);
        }
        return new Artifact(id, staged);
    }

    private Path dataPath(ExtensionDescriptor d) {
        return d.dataDirectory().isEmpty()
            ? dataRoot.resolve("ids")
                .resolve("n-" + d.id().namespace() + ".ns")
                .resolve("e-" + d.id().path().replace("/", "%2F") + ".data")
            : dataRoot.resolve("named").resolve(d.dataDirectory());
    }

    private Path prepareDataDirectory(ExtensionDescriptor spec) throws IOException {
        Path path = dataPath(spec);
        // Check an existing ancestor before creating anything through a preexisting symlink.
        Path ancestor = path;
        while (!Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
            ancestor = ancestor.getParent();
        }
        if (!ancestor.toRealPath().startsWith(dataRoot)) {
            throw new IOException("Data directory ancestor escapes runtime root: " + ancestor);
        }
        Path actual = Files.createDirectories(path).toRealPath();
        if (!actual.startsWith(dataRoot)) {
            throw new IOException("Data directory escapes runtime root: " + actual);
        }
        return actual;
    }

    private void validateCatalog(Map<NamespacedKey, Artifact> catalog) {
        var ids = new HashSet<NamespacedKey>();
        var dirs = new HashSet<String>();
        for (var a : catalog.values()) {
            for (var d : a.descriptors()) {
                if (!ids.add(d.id())) {
                    throw new IllegalArgumentException("Duplicate extension id: " + d.id());
                }
                if (!dirs.add(dataPath(d).toString().toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("Duplicate data directory: " + dataPath(d));
                }
            }
        }
    }

    /** Pre-open fresh classloaders in dependency order, without constructors or initializers. */
    private Map<NamespacedKey, Artifact> prepare(
        ExtensionGraph graph,
        Set<NamespacedKey> selected,
        List<String> messages
    )
        throws IOException {
        var result = new LinkedHashMap<NamespacedKey, Artifact>();
        try {
            for (var id : graph.order) {
                if (!selected.contains(id)) {
                    continue;
                }
                var a = new Artifact(id, graph.artifacts.get(id).staged);
                a.bound = graph.bindings.get(id);
                var providers = new ArrayList<>(hostEnvironment.providers());
                var deps = new TreeSet<NamespacedKey>();
                for (var d : a.descriptors()) {
                    deps.addAll(graph.edges.get(d.id()));
                }
                for (var dep : deps) {
                    var owner = graph.owner.get(dep);
                    if (owner.id.equals(id)) {
                        continue;
                    }
                    var provider = result.getOrDefault(owner.id, owner);
                    var spec = graph.descriptors.get(dep);
                    providers.add(
                        ClassProvider.extension(
                            dep,
                            spec.identity().version(),
                            provider.loaded.classLoader(),
                            spec.exports()
                        )
                    );
                }
                var env = new LoadEnvironment(
                    hostEnvironment.platform(),
                    hostEnvironment.meteorVersion(),
                    hostEnvironment.parent(),
                    hostEnvironment.sharedParentPackages(),
                    providers,
                    hostEnvironment.legacyFallbackHosts()
                );
                a.loaded = loader.open(a.staged, env);
                a.state = ExtensionState.LOADED;
                result.put(id, a);
            }
            return result;
        } catch (IOException | RuntimeException | LinkageError failure) {
            closeUnused(graph, result, messages);
            throw failure;
        }
    }

    private boolean startPrepared(
        ExtensionGraph graph,
        Map<NamespacedKey, Artifact> prepared,
        List<String> messages
    ) {
        NamespacedKey currentArtifact = null;
        NamespacedKey currentEntry = null;
        String phase = "start";
        try {
            for (var id : graph.order) {
                var a = prepared.get(id);
                if (a == null) {
                    continue;
                }
                currentArtifact = id;
                a.state = ExtensionState.STARTING;
                publish();
                for (var key : graph.entryOrder.get(id)) {
                    currentEntry = key;
                    var spec = graph.descriptors.get(key);
                    var dir = prepareDataDirectory(spec);
                    var lease = a.loaded.acquire(key);
                    Activation activation;
                    try {
                        activation = new Activation(
                            spec,
                            dir,
                            lease,
                            a.loaded.classLoader(),
                            hostEnvironment.parent(),
                            workers,
                            timers,
                            events,
                            hostServices
                        );
                    } catch (Throwable failure) {
                        lease.close();
                        throw failure;
                    }
                    a.activations.put(key, activation);
                    var dependencies = new ArrayList<Activation>();
                    for (var dep : new TreeSet<>(graph.edges.get(key))) {
                        var owner = graph.owner.get(dep);
                        var provider = prepared.getOrDefault(owner.id, owner);
                        var value = provider.activations.get(dep);
                        if (value == null) {
                            throw new IllegalStateException("Dependency not started: " + dep);
                        }
                        dependencies.add(value);
                    }
                    activation.dependencies(dependencies);
                    activation.start(options);
                }
            }
            // No tasks or events can call user code while any staged start hook can still fail.
            phase = "activated";
            for (var id : graph.order) {
                var a = prepared.get(id);
                if (a == null) {
                    continue;
                }
                currentArtifact = id;
                for (var activation : a.activations.values()) {
                    currentEntry = activation.descriptor.id();
                    activation.activate(options);
                }
                a.state = ExtensionState.ACTIVE;
                a.diagnostic = "";
                publish();
            }
            return true;
        } catch (Throwable failure) {
            // LifecycleCoordinator also captures user Errors. Retain only scalar diagnostics here.
            messages.add(
                "Activation failed ("
                    + phase
                    + ", artifact "
                    + currentArtifact
                    + ", entry "
                    + currentEntry
                    + "): "
                    + diagnostic(failure)
            );
            return false;
        }
    }

    private boolean stopPrepared(
        ExtensionGraph graph,
        Map<NamespacedKey, Artifact> prepared,
        List<String> messages
    ) {
        var deadline = Deadline.after(options.drainTimeout());
        for (var id : graph.order.reversed()) {
            var a = prepared.get(id);
            if (a != null && !retire(a, deadline, messages)) {
                return false;
            }
        }
        return true;
    }

    private boolean stopLoaded(Set<NamespacedKey> affected, List<String> messages, boolean force) {
        if (!retainedPrepared.isEmpty()) {
            messages.add("Unretired prepared loaders must be closed via shutdown first");
            return false;
        }
        var order = ExtensionGraph.sort(boundGraph(), Comparator.naturalOrder(), "active artifact")
            .reversed();
        var deadline = Deadline.after(options.drainTimeout());
        if (force) {
            // Withdraw all selected managed entrypoints even if a dependent cannot retire.
            // Provider resources remain intact until every dependent has physically retired.
            for (var id : order) {
                if (affected.contains(id)) {
                    var a = require(id);
                    a.state = ExtensionState.STOPPING;
                    for (var activation : a.activations.values()) {
                        if (activation.state != ExtensionState.INACTIVE) {
                            activation.seal();
                        }
                    }
                }
            }
            publish();
        }
        for (var id : order) {
            if (affected.contains(id)) {
                if (!retire(require(id), deadline, messages)) {
                    if (force) {
                        messages.add("Force requested; unsafe physical unload refused");
                        for (var waiting : affected) {
                            var pending = require(waiting);
                            if (pending.hasLoader() && pending.state == ExtensionState.STOPPING) {
                                pending.state = ExtensionState.BLOCKED;
                                pending.diagnostic = "Waiting for dependent retirement: " + id;
                                for (var activation : pending.activations.values()) {
                                    if (activation.state != ExtensionState.INACTIVE) {
                                        activation.state = ExtensionState.BLOCKED;
                                    }
                                }
                            }
                        }
                    }
                    return false;
                }
            }
        }
        return true;
    }

    private boolean retire(Artifact a, Deadline deadline, List<String> messages) {
        if (!a.hasLoader()) {
            return true;
        }
        a.state = ExtensionState.STOPPING;
        try {
            var remaining = a.activations.values().stream()
                .filter(x -> x.state != ExtensionState.INACTIVE)
                .toList();
            for (var activation : remaining) {
                activation.seal();
            }
            publish();
            for (var activation : remaining.reversed()) {
                if (!activation.drain(deadline)) {
                    throw new IllegalStateException("Managed work still running: " + activation.id);
                }
            }
            for (var activation : remaining.reversed()) {
                activation.retire();
            }
            a.loaded.close();
            a.loaded = null;
            a.activations.clear();
            a.bound = Set.of();
            a.state = ExtensionState.INACTIVE;
            a.diagnostic = "";
            publish();
            return true;
        } catch (Throwable failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            a.state = ExtensionState.BLOCKED;
            for (var activation : a.activations.values()) {
                if (activation.state != ExtensionState.INACTIVE) {
                    activation.state = ExtensionState.BLOCKED;
                }
            }
            a.diagnostic = diagnostic(failure);
            messages.add("Blocked " + a.id + ": " + a.diagnostic);
            publish();
            return false;
        }
    }

    private boolean closeUnused(
        ExtensionGraph graph,
        Map<NamespacedKey, Artifact> prepared,
        List<String> messages
    ) {
        for (var id : graph.order.reversed()) {
            var a = prepared.get(id);
            if (a == null || a.loaded == null) {
                continue;
            }
            try {
                a.loaded.close();
                a.loaded = null;
            } catch (Exception ex) {
                messages.add("Prepared loader closure failed: " + diagnostic(ex));
                // Retain this and all earlier providers until the next cleanup attempt.
                for (var key : graph.order.reversed()) {
                    var open = prepared.get(key);
                    if (open != null && open.loaded != null && !retainedPrepared.contains(open)) {
                        retainedPrepared.add(open);
                    }
                }
                return false;
            }
        }
        return true;
    }

    private boolean closeRetainedPrepared(List<String> messages) {
        while (!retainedPrepared.isEmpty()) {
            var a = retainedPrepared.getFirst();
            try {
                a.loaded.close();
                a.loaded = null;
                retainedPrepared.removeFirst();
                if (!references(a.staged)) {
                    discard(a.staged, messages);
                }
            } catch (Exception ex) {
                messages.add("Prepared loader still blocked: " + diagnostic(ex));
                return false;
            }
        }
        return true;
    }

    private boolean references(StagedJar staged) {
        return installed.values().stream().anyMatch(a -> a.staged == staged)
            || retainedPrepared.stream().anyMatch(a -> a.staged == staged)
            || retainedArchives.contains(staged)
            || recovery != null && recovery.originals().containsValue(staged);
    }

    private void retain(StagedJar staged) {
        if (!retainedArchives.contains(staged)) {
            retainedArchives.add(staged);
        }
    }

    private void discard(StagedJar staged, List<String> messages) {
        try {
            staged.close();
        } catch (IOException | RuntimeException ex) {
            retain(staged);
            messages.add("Staged archive cleanup deferred: " + diagnostic(ex));
        }
    }

    private static String diagnostic(Throwable failure) {
        if (failure instanceof LifecycleException lifecycle) {
            return lifecycle.failures().stream()
                .map(
                    f -> f.component()
                        + "/"
                        + f.phase()
                        + "/"
                        + f.operation()
                        + ": "
                        + basic(f.cause())
                )
                .reduce((a, b) -> a + "; " + b)
                .orElse("Lifecycle failure");
        }
        return basic(failure);
    }

    private static String basic(Throwable failure) {
        String message;
        if (failure.getClass().getClassLoader() == null
            || failure.getClass().getClassLoader() == ExtensionRuntime.class.getClassLoader()) {
            try {
                message = failure.getMessage();
            } catch (Throwable ignored) {
                message = "(message unavailable)";
            }
        } else {
            message = "(module-defined error; type only)";
        }
        if (message != null && message.length() > 8192) {
            message = message.substring(0, 8192) + "…";
        }
        return failure.getClass().getName() + (message == null ? "" : ": " + message);
    }
}
