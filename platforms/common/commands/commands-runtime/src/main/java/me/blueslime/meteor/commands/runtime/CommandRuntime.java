package me.blueslime.meteor.commands.runtime;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.scheduler.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.*;
import java.util.function.Consumer;

import static me.blueslime.meteor.commands.api.CommandStatus.*;

/**
 * Bounded neutral literal dispatcher. Registration is atomic, callbacks never run under registry
 * locks, and accepted parse/completion/handler callbacks remain accounted for until physical
 * retirement. The host owns the supplied platform scheduler.
 */
public final class CommandRuntime implements CommandService {
    private final PlatformScheduler scheduler;
    private final CommandLimits limits;
    private final Consumer<Throwable> diagnostics;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private final Map<NamespacedKey, Binding> ids = new LinkedHashMap<>();
    private final Map<String, Binding> labels = new LinkedHashMap<>();
    private final Set<Scope> scopes = new LinkedHashSet<>();
    private final ThreadLocal<Integer> callbackDepth = new ThreadLocal<>();
    private volatile CommandRoutes routes = new CommandRoutes(0, List.of());
    private volatile Map<NamespacedKey, Long> routeGenerations = Map.of();
    private final CopyOnWriteArrayList<Runnable> routeObservers = new CopyOnWriteArrayList<>();
    private long nextGeneration;
    private volatile boolean closed;
    private int outstanding;

    public CommandRuntime(
        PlatformScheduler scheduler,
        CommandLimits limits,
        Consumer<Throwable> diagnostics
    ) {
        this.scheduler = Objects.requireNonNull(scheduler);
        this.limits = Objects.requireNonNull(limits);
        this.diagnostics = Objects.requireNonNull(diagnostics);
    }

    public CommandRuntime(PlatformScheduler scheduler, CommandLimits limits) {
        this(
            scheduler,
            limits,
            error -> System.getLogger(CommandRuntime.class.getName())
                .log(System.Logger.Level.ERROR, "Command callback failed", error)
        );
    }

    @Override
    public CommandScope openScope(NamespacedKey owner, CommandCallbackGate gate) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(gate);
        lock.lock();
        try {
            if (closed) {
                throw new RejectedExecutionException("Command runtime is sealed");
            }
            var scope = new Scope(owner, gate, scheduler.openScope(owner));
            scopes.add(scope);
            return scope;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public CommandRoutes routes() {
        return routes;
    }

    @Override
    public boolean isCurrent(CommandRoute.Token token) {
        return !closed && Objects.equals(routeGenerations.get(token.id()), token.generation());
    }

    @Override
    public AutoCloseable observeRoutes(Runnable listener) {
        Objects.requireNonNull(listener);
        lock.lock();
        try {
            if (closed) {
                throw new RejectedExecutionException("Command runtime is sealed");
            }
            routeObservers.add(listener);
        } finally {
            lock.unlock();
        }
        return () -> routeObservers.remove(listener);
    }

    private void notifyRoutes() {
        for (var observer : routeObservers) {
            try {
                observer.run();
            } catch (RuntimeException failure) {
                try {
                    diagnostics.accept(failure);
                } catch (RuntimeException ignored) {}
            }
        }
    }

    private void refresh() { // lock held
        var copy = new ArrayList<CommandRoute>();
        var current = new HashMap<NamespacedKey, Long>();
        for (var entry : ids.values()) {
            copy.add(entry.route());
            current.put(entry.route().id(), entry.route().generation());
        }
        routeGenerations = Map.copyOf(current);
        routes = new CommandRoutes(Math.incrementExact(routes.revision()), List.copyOf(copy));
    }

    private record NodeDepth(
        CommandNode node,
        int depth
    ) {}

    private void validateTree(CommandNode root) {
        var stack = new ArrayDeque<NodeDepth>();
        stack.push(new NodeDepth(root, 1));
        int visited = 0;
        while (!stack.isEmpty()) {
            var current = stack.pop();
            if (++visited > limits.maxNodesPerTree() || current.depth() > limits.maxDepth()) {
                throw new IllegalArgumentException("Command tree exceeds complexity limit");
            }
            current.node()
                .endpoint()
                .ifPresent(
                    e -> {
                        if (e.arguments().size() + current.depth() > limits.maxTokens()) {
                            throw new IllegalArgumentException(
                                "Endpoint exceeds token budget"
                            );
                        }
                    }
                );
            if (current.node().labels().size() > limits.maxNodesPerTree()
                || current.node().permissions().size() > limits.maxNodesPerTree()) {
                throw new IllegalArgumentException("Node aliases/permissions exceed limit");
            }
            for (var child : current.node().children()) {
                stack.push(new NodeDepth(child, current.depth() + 1));
            }
        }
    }

    private record Binding(
        CommandDefinition definition,
        Scope scope,
        Batch batch,
        CommandRoute route
    ) {}

    private final class Batch implements CommandRegistration {
        private final Set<NamespacedKey> keys;
        private final Scope scope;
        private volatile boolean active = true;

        Batch(Set<NamespacedKey> keys, Scope scope) {
            this.keys = Set.copyOf(keys);
            this.scope = scope;
        }

        @Override
        public Set<NamespacedKey> ids() {
            return keys;
        }

        @Override
        public boolean isActive() {
            return active;
        }

        @Override
        public void close() {
            boolean removed;
            lock.lock();
            try {
                removed = withdraw(this);
                if (removed) {
                    refresh();
                }
            } finally {
                lock.unlock();
            }
            if (removed) {
                notifyRoutes();
            }
        }
    }

    private boolean withdraw(Batch batch) { // lock held
        if (!batch.active) {
            return false;
        }
        batch.active = false;
        for (var key : batch.keys) {
            var binding = ids.get(key);
            if (binding != null && binding.batch == batch) {
                ids.remove(key);
                binding.definition.root().labels().forEach(label -> labels.remove(label, binding));
                labels.remove(key.toString(), binding);
            }
        }
        batch.scope.batches.remove(batch);
        return true;
    }

    private CommandRegistration register(Scope scope, List<CommandDefinition> definitions) {
        var list = List.copyOf(definitions);
        if (list.isEmpty() || list.size() > limits.maxRoots()) {
            throw new IllegalArgumentException("Invalid command batch size");
        }
        var keys = new LinkedHashSet<NamespacedKey>();
        var names = new LinkedHashSet<String>();
        var trees = new ArrayList<CommandTree>();
        for (var definition : list) {
            validateTree(definition.root());
            trees.add(CommandTree.from(definition.root()));
            if (!keys.add(definition.id()) || !names.add(definition.id().toString())) {
                throw new IllegalArgumentException("Duplicate command id: " + definition.id());
            }
            for (var label : definition.root().labels()) {
                if (!names.add(label)) {
                    throw new IllegalArgumentException("Duplicate root route: " + label);
                }
            }
        }
        CommandRegistration result;
        lock.lock();
        try {
            if (closed || scope.closed) {
                throw new RejectedExecutionException("Command scope is sealed");
            }
            if (ids.size() + list.size() > limits.maxRoots()) {
                throw new RejectedExecutionException("Command registry root limit");
            }
            for (var key : keys) {
                if (ids.containsKey(key)) {
                    throw new IllegalArgumentException("Command id already registered: " + key);
                }
            }
            for (var label : names) {
                if (labels.containsKey(label)) {
                    throw new IllegalArgumentException(
                        "Command label already registered: " + label
                    );
                }
            }
            var batch = new Batch(keys, scope);
            int i = 0;
            for (var definition : list) {
                var root = definition.root();
                nextGeneration = Math.incrementExact(nextGeneration);
                var route = new CommandRoute(
                    definition.id(),
                    scope.owner,
                    root.labels(),
                    root.description(),
                    nextGeneration,
                    trees.get(i++)
                );
                var binding = new Binding(definition, scope, batch, route);
                ids.put(definition.id(), binding);
                labels.put(definition.id().toString(), binding);
                for (var label : root.labels()) {
                    labels.put(label, binding);
                }
            }
            scope.batches.add(batch);
            refresh();
            result = batch;
        } finally {
            lock.unlock();
        }
        notifyRoutes();
        return result;
    }

    private record Admission(
        Call call,
        CommandStatus rejection
    ) {}

    private Admission admit(String label, CommandRoute.Token expected) {
        lock.lock();
        try {
            if (closed) {
                return new Admission(null, CANCELLED);
            }
            var binding = labels.get(label.toLowerCase(Locale.ROOT));
            if (binding == null) {
                return new Admission(null, UNKNOWN_COMMAND);
            }
            if (expected != null && !binding.route.token().equals(expected)) {
                return new Admission(null, CANCELLED);
            }
            var scope = binding.scope;
            if (scope.closed) {
                return new Admission(null, CANCELLED);
            }
            if (outstanding >= limits.maxOutstanding() || scope.active >= limits.maxPerScope()) {
                return new Admission(null, BUSY);
            }
            outstanding++;
            scope.active++;
            return new Admission(new Call(binding), null);
        } finally {
            lock.unlock();
        }
    }

    private final class Call {
        private final Binding binding;
        private final CompletableFuture<CommandResult> completion = new CompletableFuture<>();
        private final CompletionStage<CommandResult> view = completion.minimalCompletionStage();
        private boolean retired;

        Call(Binding binding) {
            this.binding = binding;
        }

        boolean cancelled() {
            return closed || binding.scope.closed || !binding.batch.active;
        }

        <T> T guarded(Callable<T> work) throws Exception {
            if (cancelled()) {
                throw new CancellationException("Command scope closed");
            }
            Integer before = callbackDepth.get();
            callbackDepth.set(before == null ? 1 : before + 1);
            try {
                var gate = binding.scope.gate;
                if (gate == null) {
                    throw new CancellationException("Command scope retired");
                }
                return gate.invoke(work);
            } finally {
                if (before == null) {
                    callbackDepth.remove();
                } else {
                    callbackDepth.set(before);
                }
            }
        }

        void finish(CommandResult value) {
            lock.lock();
            try {
                if (retired) {
                    return;
                }
                retired = true;
                outstanding--;
                binding.scope.active--;
                changed.signalAll();
            } finally {
                lock.unlock();
            }
            completion.complete(value);
        }
    }

    private static CommandResult rejection(CommandStatus reason) {
        return switch (reason) {
        case UNKNOWN_COMMAND -> CommandResult.of(reason, "Unknown command");
        case CANCELLED -> CommandResult.of(reason, "Command is no longer active");
        case BUSY -> CommandResult.of(reason, "Command capacity reached; try again");
        case DENIED -> CommandResult.of(reason, "You cannot use this command");
        default -> CommandResult.of(reason, "Command unavailable");
        };
    }

    private static CompletionStage<CommandResult> done(CommandResult result) {
        return CompletableFuture.completedFuture(result).minimalCompletionStage();
    }

    private static boolean allowed(CommandSource source, CommandNode node) {
        try {
            if (!source.isCurrent() || !node.sources().contains(source.kind())) {
                return false;
            }
            for (var permission : node.permissions()) {
                if (!source.hasPermission(permission)) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static boolean allowed(CommandSource source, List<CommandNode> chain) {
        for (var node : chain) {
            if (!allowed(source, node)) {
                return false;
            }
        }
        return true;
    }

    private static final class UserError extends Exception {
        final CommandResult result;

        UserError(CommandResult result) {
            this.result = result;
        }
    }

    private record PathPlan(
        CommandNode node,
        List<CommandNode> chain,
        List<String> path,
        int argumentStart
    ) {}

    private PathPlan path(CommandSource source, Binding binding, List<CommandLexer.Token> tokens)
        throws UserError {
        var node = binding.definition.root();
        var chain = new ArrayList<CommandNode>();
        var names = new ArrayList<String>();
        chain.add(node);
        names.add(node.literal());
        if (!allowed(source, node)) {
            throw new UserError(rejection(DENIED));
        }
        int index = 1;
        while (index < tokens.size()) {
            var found = node.child(tokens.get(index).text());
            if (found.isEmpty()) {
                break;
            }
            node = found.get();
            chain.add(node);
            names.add(node.literal());
            index++;
            if (!allowed(source, node)) {
                throw new UserError(rejection(DENIED));
            }
        }
        return new PathPlan(node, List.copyOf(chain), List.copyOf(names), index);
    }

    private record Plan(
        PathPlan path,
        CommandEndpoint endpoint,
        CommandContext context
    ) {}

    private Plan plan(Call call, CommandSource source, List<CommandLexer.Token> tokens)
        throws Exception {
        var path = path(source, call.binding, tokens);
        var endpoint = path.node
            .endpoint()
            .orElseThrow(
                () -> {
                    var allowedChildren = path.node.children().stream()
                        .filter(c -> allowed(source, c))
                        .map(CommandNode::literal)
                        .toList();
                    String usage = "/"
                        + String.join(" ", path.path)
                        + (allowedChildren.isEmpty()
                            ? ""
                            : " <"
                                + String.join(
                                    "|",
                                    allowedChildren
                                )
                                + ">");
                    return new UserError(
                        CommandResult.usage(
                            path.argumentStart == tokens.size()
                                ? INCOMPLETE
                                : UNKNOWN_SUBCOMMAND,
                            path.argumentStart == tokens.size()
                                ? "A subcommand is required"
                                : "Unknown subcommand",
                            usage
                        )
                    );
                }
            );
        var values = parseArguments(call, source, path, endpoint, tokens, false);
        var context = new CommandContext(
            source,
            call.binding.definition.id(),
            path.path,
            values,
            call::cancelled
        );
        return new Plan(path, endpoint, context);
    }

    private ArgumentValues parseArguments(
        Call call,
        CommandSource source,
        PathPlan path,
        CommandEndpoint endpoint,
        List<CommandLexer.Token> tokens,
        boolean partial
    )
        throws Exception {
        var values = new LinkedHashMap<ArgumentKey<?>, Object>();
        int index = path.argumentStart;
        for (var arg : endpoint.arguments()) {
            if (index == tokens.size()) {
                if (arg.required() && !partial) {
                    throw new UserError(
                        CommandResult.usage(
                            INCOMPLETE,
                            "Missing argument: " + arg.key().name(),
                            endpoint.usage(path.path)
                        )
                    );
                }
                break;
            }
            String value;
            if (arg.mode() == Argument.Mode.GREEDY) {
                value = String.join(
                    " ",
                    tokens.subList(index, tokens.size()).stream()
                        .map(CommandLexer.Token::text)
                        .toList()
                );
                index = tokens.size();
            } else {
                value = tokens.get(index++).text();
            }
            try {
                Object parsed = call.guarded(
                    () -> arg.type().parse(source, ArgumentValues.of(values), value)
                );
                values.put(
                    arg.key(),
                    arg.key()
                        .type()
                        .cast(
                            Objects.requireNonNull(
                                parsed,
                                "Argument parser returned null"
                            )
                        )
                );
            } catch (ArgumentParseException ex) {
                throw new UserError(
                    CommandResult.usage(
                        INVALID_ARGUMENT,
                        arg.key().name() + ": " + ex.getMessage(),
                        endpoint.usage(path.path)
                    )
                );
            }
        }
        if (index != tokens.size()) {
            throw new UserError(
                CommandResult.usage(
                    INVALID_ARGUMENT,
                    "Unexpected argument",
                    endpoint.usage(path.path)
                )
            );
        }
        return ArgumentValues.of(values);
    }

    private CommandResult failure(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof CancellationException) {
            return rejection(CANCELLED);
        }
        if (error instanceof RejectedExecutionException) {
            return rejection(BUSY);
        }
        try {
            diagnostics.accept(error);
        } catch (Throwable ignored) {}
        return CommandResult.of(FAILED, "Command failed; see server diagnostics");
    }

    private CommandResult invoke(Call call, Plan plan, CommandContext.Cancellation cancellation)
        throws Exception {
        if (call.cancelled() || cancellation.requested()) {
            return rejection(CANCELLED);
        }
        // Recheck on the destination affinity immediately before invoking user code.
        if (!allowed(plan.context.source(), plan.path.chain)) {
            return rejection(DENIED);
        }
        var context = new CommandContext(
            plan.context.source(),
            plan.context.command(),
            plan.context.path(),
            plan.context.arguments(),
            () -> call.cancelled() || cancellation.requested()
        );
        var result = call.guarded(
            () -> Objects.requireNonNull(
                plan.endpoint.handler().execute(context),
                "Command handler returned null"
            )
        );
        return context.cancellation().requested() ? rejection(CANCELLED) : result;
    }

    @Override
    public CompletionStage<CommandResult> dispatch(CommandSource source, String input) {
        return dispatchInternal(null, source, input);
    }

    @Override
    public CompletionStage<CommandResult> dispatch(
        CommandRoute.Token expected,
        CommandSource source,
        String input
    ) {
        return dispatchInternal(Objects.requireNonNull(expected), source, input);
    }

    private CompletionStage<CommandResult> dispatchInternal(
        CommandRoute.Token expected,
        CommandSource source,
        String input
    ) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(input);
        CommandLexer.Parsed parsed;
        try {
            parsed = CommandLexer.parse(input, limits, false);
        } catch (CommandLexer.Syntax ex) {
            return done(CommandResult.of(INVALID_ARGUMENT, ex.getMessage()));
        }
        if (parsed.complete().isEmpty()) {
            return done(rejection(UNKNOWN_COMMAND));
        }
        var admitted = admit(parsed.complete().getFirst().text(), expected);
        if (admitted.call == null) {
            return done(rejection(admitted.rejection));
        }
        var call = admitted.call;
        try {
            var plan = plan(call, source, parsed.complete());
            if (call.cancelled()) {
                call.finish(rejection(CANCELLED));
                return call.view;
            }
            if (!allowed(source, plan.path.chain)) {
                call.finish(rejection(DENIED));
                return call.view;
            }
            if (plan.endpoint.execution() instanceof CommandExecution.Caller) {
                call.finish(invoke(call, plan, () -> false));
            } else {
                var target = switch (plan.endpoint.execution()) {
                case CommandExecution.Source ignored ->
                    source.affinity()
                        .orElseThrow(
                            () -> new UserError(
                                CommandResult.of(
                                    UNSUPPORTED,
                                    "Source has no native execution target"
                                )
                            )
                        );
                case CommandExecution.Target(var value) -> value;
                case CommandExecution.Dynamic(var resolver) ->
                    Objects.requireNonNull(
                        call.guarded(() -> resolver.resolve(plan.context))
                    );
                case CommandExecution.Caller ignored -> throw new AssertionError();
                };
                if (!scheduler.supports(target, ScheduleDelay.immediate())) {
                    call.finish(CommandResult.of(UNSUPPORTED, "Execution target unavailable"));
                } else {
                    var scheduled = call.binding.scope.schedulerScope.submit(
                        target,
                        token -> invoke(call, plan, token::requested)
                    );
                    scheduled
                        .result()
                        .whenComplete(
                            (value, error) -> call.finish(
                                error == null
                                    ? value
                                    : call.cancelled()
                                        ? rejection(CANCELLED)
                                        : failure(error)
                            )
                        );
                }
            }
        } catch (UserError ex) {
            call.finish(ex.result);
        } catch (Throwable error) {
            call.finish(call.cancelled() ? rejection(CANCELLED) : failure(error));
        }
        return call.view;
    }

    private List<String> rootCandidates(CommandSource source, String prefix) {
        List<Map.Entry<String, Binding>> snapshot;
        lock.lock();
        try {
            if (closed) {
                return List.of();
            }
            snapshot = labels.entrySet().stream()
                .map(e -> Map.entry(e.getKey(), e.getValue()))
                .toList();
        } finally {
            lock.unlock();
        }
        var candidates = new TreeSet<String>();
        boolean namespaced = prefix.contains(":");
        for (var entry : snapshot) {
            String label = entry.getKey();
            if (label.contains(":") != namespaced || entry.getValue().scope.closed) {
                continue;
            }
            if (starts(label, prefix) && allowed(source, entry.getValue().definition.root())) {
                candidates.add(label);
            }
        }
        return candidates.stream().limit(limits.maxSuggestions()).toList();
    }

    private static boolean starts(String text, String prefix) {
        return text.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private List<CommandSuggestion> suggestions(
        CommandLexer.Token prefix,
        Collection<ArgumentSuggestion> candidates
    ) {
        var result = new ArrayList<CommandSuggestion>();
        var seen = new HashSet<String>();
        int scanned = 0;
        for (var candidate : candidates) {
            if (++scanned > Math.max(256L, (long) limits.maxSuggestions() * 32)) {
                break;
            }
            if (candidate == null
                || candidate.text().length() > limits.maxInputChars()
                || candidate.text().chars().anyMatch(Character::isISOControl)
                || !starts(candidate.text(), prefix.text())) {
                continue;
            }
            String replacement = CommandLexer.escape(candidate.text());
            var tooltip = candidate
                .tooltip()
                .filter(
                    text -> text.length() <= limits.maxInputChars()
                        && text.chars()
                            .noneMatch(Character::isISOControl)
                );
            if (seen.add(replacement)) {
                result.add(
                    new CommandSuggestion(prefix.start(), prefix.end(), replacement, tooltip)
                );
            }
            if (result.size() >= limits.maxSuggestions()) {
                break;
            }
        }
        return List.copyOf(result);
    }

    @Override
    public List<CommandSuggestion> suggest(CommandSource source, String input) {
        return suggestInternal(null, source, input);
    }

    @Override
    public List<CommandSuggestion> suggest(
        CommandRoute.Token expected,
        CommandSource source,
        String input
    ) {
        return suggestInternal(Objects.requireNonNull(expected), source, input);
    }

    private List<CommandSuggestion> suggestInternal(
        CommandRoute.Token expected,
        CommandSource source,
        String input
    ) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(input);
        CommandLexer.Parsed lexed;
        try {
            lexed = CommandLexer.parse(input, limits, true);
        } catch (CommandLexer.Syntax ex) {
            return List.of();
        }
        var tokens = lexed.complete();
        var prefix = lexed.prefix();
        if (tokens.isEmpty()) {
            return expected == null
                ? suggestions(
                    prefix,
                    rootCandidates(source, prefix.text()).stream()
                        .map(ArgumentSuggestion::of)
                        .toList()
                )
                : List.of();
        }
        var admitted = admit(tokens.getFirst().text(), expected);
        if (admitted.call == null) {
            return List.of();
        }
        var call = admitted.call;
        try {
            var path = path(source, call.binding, tokens);
            var result = new ArrayList<ArgumentSuggestion>();
            var reserved = new HashSet<String>();
            if (path.argumentStart == tokens.size()) {
                for (var child : path.node.children()) {
                    reserved.addAll(child.labels());
                    if (allowed(source, child)) {
                        child.labels().forEach(label -> result.add(ArgumentSuggestion.of(label)));
                    }
                }
            }
            var endpoint = path.node.endpoint();
            if (endpoint.isPresent()) {
                var ep = endpoint.get();
                int consumed = tokens.size() - path.argumentStart;
                // For the final greedy argument, preceding tokens are part of that argument, not
                // new arguments.
                int argIndex = consumed;
                if (!ep.arguments().isEmpty()
                    && ep.arguments().getLast().mode() == Argument.Mode.GREEDY) {
                    argIndex = Math.min(argIndex, ep.arguments().size() - 1);
                }
                if (argIndex < ep.arguments().size()) {
                    int end = Math.min(tokens.size(), path.argumentStart + argIndex);
                    var values = parseArguments(call, source, path, ep, tokens.subList(0, end), true);
                    var argument = ep.arguments().get(argIndex);
                    if (!allowed(source, path.chain)) {
                        return List.of();
                    }
                    var supplied = call.guarded(
                        () -> argument.type()
                            .suggestDetailed(
                                source,
                                values,
                                prefix.text()
                            )
                    );
                    int scanned = 0;
                    for (var candidate : Objects.requireNonNull(supplied, "Suggestion provider returned null")) {
                        if (++scanned > Math.max(256L, (long) limits.maxSuggestions() * 32)) {
                            break;
                        }
                        if (candidate != null
                            && !reserved.contains(candidate.text().toLowerCase(Locale.ROOT))) {
                            result.add(candidate);
                        }
                    }
                }
            }
            if (call.cancelled() || !allowed(source, path.chain)) {
                return List.of();
            }
            return suggestions(prefix, result);
        } catch (UserError | CancellationException ignored) {
            return List.of();
        } catch (Throwable error) {
            failure(error);
            return List.of();
        } finally {
            call.finish(CommandResult.success());
        }
    }

    private final class Scope implements CommandScope {
        final NamespacedKey owner;
        volatile CommandCallbackGate gate;
        final SchedulerScope schedulerScope;
        final Set<Batch> batches = new LinkedHashSet<>();
        volatile boolean closed;
        int active;

        Scope(NamespacedKey owner, CommandCallbackGate gate, SchedulerScope schedulerScope) {
            this.owner = owner;
            this.gate = gate;
            this.schedulerScope = schedulerScope;
        }

        @Override
        public NamespacedKey owner() {
            return owner;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }

        @Override
        public int outstanding() {
            lock.lock();
            try {
                return active;
            } finally {
                lock.unlock();
            }
        }

        @Override
        public CommandRegistration registerAll(List<CommandDefinition> definitions) {
            return CommandRuntime.this.register(this, definitions);
        }

        @Override
        public void shutdown() {
            boolean removed = false;
            lock.lock();
            try {
                closed = true;
                for (var batch : List.copyOf(batches)) {
                    removed |= withdraw(batch);
                }
                if (removed) {
                    refresh();
                }
            } finally {
                lock.unlock();
            }
            if (removed) {
                notifyRoutes();
            }
            schedulerScope.shutdown();
        }

        @Override
        public boolean awaitIdle(Duration timeout) throws InterruptedException {
            Objects.requireNonNull(timeout);
            if (timeout.isNegative()) {
                throw new IllegalArgumentException("Negative timeout");
            }
            if (callbackDepth.get() != null) {
                throw new IllegalStateException("Cannot join commands from their own callback");
            }
            long start = System.nanoTime(), nanos = timeout.toNanos();
            lock.lockInterruptibly();
            try {
                long remaining = nanos;
                while (active != 0) {
                    if (remaining <= 0) {
                        return false;
                    }
                    remaining = changed.awaitNanos(remaining);
                }
            } finally {
                lock.unlock();
            }
            return schedulerScope.awaitIdle(
                Duration.ofNanos(
                    Math.max(0L, nanos - Math.max(0L, System.nanoTime() - start))
                )
            );
        }

        @Override
        public void close() {
            shutdown();
            try {
                if (!awaitIdle(limits.closeTimeout())) {
                    throw new CommandShutdownException("Command callbacks still active: " + owner);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new CommandShutdownException("Interrupted draining commands", ex);
            }
            schedulerScope.close();
            lock.lock();
            try {
                gate = null;
                scopes.remove(this);
            } finally {
                lock.unlock();
            }
        }
    }

    @Override
    public void close() {
        if (callbackDepth.get() != null) {
            throw new IllegalStateException("Cannot close runtime from its own callback");
        }
        List<Scope> copy;
        lock.lock();
        try {
            closed = true;
            copy = List.copyOf(scopes);
        } finally {
            lock.unlock();
        }
        RuntimeException sealFailure = null;
        for (var scope : copy) {
            try {
                scope.shutdown();
            } catch (RuntimeException ex) {
                if (sealFailure == null) {
                    sealFailure = ex;
                } else if (sealFailure != ex) {
                    sealFailure.addSuppressed(ex);
                }
            }
        }
        if (sealFailure != null) {
            throw new CommandShutdownException(
                "Unable to seal command scheduler scopes",
                sealFailure
            );
        }
        long start = System.nanoTime(), nanos = limits.closeTimeout().toNanos();
        try {
            for (var scope : copy) {
                long remaining = Math.max(0L, nanos - Math.max(0L, System.nanoTime() - start));
                if (!scope.awaitIdle(Duration.ofNanos(remaining))) {
                    throw new CommandShutdownException(
                        "Command callbacks still active: " + scope.owner
                    );
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CommandShutdownException("Interrupted draining commands", ex);
        }
        for (var scope : copy) {
            scope.close();
        }
        routeObservers.clear();
    }
}
