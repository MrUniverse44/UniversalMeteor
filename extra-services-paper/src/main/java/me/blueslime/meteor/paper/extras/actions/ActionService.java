package me.blueslime.meteor.paper.extras.actions;

import me.blueslime.meteor.paper.extras.actions.api.Action;

import me.blueslime.meteor.paper.extras.actions.compiler.ActionCompiler;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionParser;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionScriptLoader;

import me.blueslime.meteor.paper.extras.actions.cooldown.CooldownAction;
import me.blueslime.meteor.paper.extras.actions.cooldown.CooldownService;

import me.blueslime.meteor.paper.extras.actions.dispatch.*;

import me.blueslime.meteor.paper.extras.actions.list.*;
import me.blueslime.meteor.paper.extras.actions.list.packet.*;

import me.blueslime.meteor.paper.extras.actions.list.server.ServerAction;
import me.blueslime.meteor.paper.extras.actions.list.server.ServerTransferService;
import me.blueslime.meteor.paper.extras.actions.list.server.ServerTransferSettings;

import me.blueslime.meteor.paper.extras.actions.registry.ActionRegistry;

import me.blueslime.meteor.paper.extras.actions.runtime.ActionPlan;
import me.blueslime.meteor.paper.extras.actions.runtime.PreparedActionPlan;

import me.blueslime.meteor.paper.extras.runtime.ExecutionRuntimeService;
import me.blueslime.meteor.paper.extras.runtime.MainThreadBridge;

import me.blueslime.meteor.paper.extras.runtime.context.ContextKeys;
import me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext;

import me.blueslime.meteor.paper.extras.runtime.text.ExecutionTextResolver;

import me.blueslime.meteor.paper.extras.runtime.value.RuntimeValueCompiler;

import me.blueslime.meteor.platforms.api.Project;
import me.blueslime.meteor.platforms.api.service.PlatformService;

import org.bukkit.entity.Player;

import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.time.Duration;
import java.nio.file.Path;
import java.util.ArrayList;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;

import java.util.concurrent.atomic.AtomicBoolean;

public class ActionService
        implements PlatformService {

    private final ActionRegistry registry =
            new ActionRegistry();

    private final ActionParser parser =
            new ActionParser();

    private final CooldownService cooldowns =
            new CooldownService();

    private final Set<String> internalActions =
            ConcurrentHashMap.newKeySet();

    private final Set<String> externalActions =
            ConcurrentHashMap.newKeySet();

    private final Semaphore preparationSlots = new Semaphore(64);

    private final ExecutorService executor;

    private final ExecutionRuntimeService runtime;

    private final MainThreadBridge mainThread;

    private final ExecutionTextResolver textResolver;

    private final RuntimeValueCompiler runtimeValues;

    private final ActionCompiler compiler;

    private final ActionDispatcher dispatcher;

    private final ServerTransferService serverTransfers;

    private final PacketEntityService packetEntities;

    private final AtomicBoolean initialized =
            new AtomicBoolean(false);

    public ActionService() {
        registerImpl(
                ActionService.class,
                this,
                true
        );

        JavaPlugin plugin =
                getPlugin().to(
                        JavaPlugin.class
                );

        this.runtime =
                fetch(
                        ExecutionRuntimeService.class
                );

        this.mainThread =
                runtime.mainThread();

        this.textResolver =
                runtime.text();

        this.runtimeValues =
                new RuntimeValueCompiler(
                        (input, context) ->
                                resolveRuntimeText(
                                        context,
                                        input
                                )
                );

        String name = fetch(Project.class).name();

        ThreadFactory threadFactory =
                Thread.ofVirtual()
                        .name(
                                name + "-action-",
                                0
                        )
                        .factory();

        this.executor =
                Executors.newThreadPerTaskExecutor(
                        threadFactory
                );

        this.dispatcher =
                new ActionDispatcher(
                        plugin,
                        executor,

                        /*
                         * Maximum simultaneously-active
                         * ActionPlans.
                         */
                        512
                );

        this.packetEntities = new PacketEntityService(plugin, executor);
        this.compiler = new ActionCompiler(registry, parser, runtimeValues, packetEntities);

        this.serverTransfers =
                new ServerTransferService(
                        plugin,
                        this,
                        mainThread,
                        ServerTransferSettings
                                .builder()
                                .processInterval(
                                        Duration.ofMillis(
                                                50
                                        )
                                )
                                .maxQueueSizePerServer(
                                        10_000
                                )
                                .maxGlobalQueueSize(
                                        50_000
                                )
                                .maxMessagesPerSyncBatch(
                                        32
                                )
                );

        registerLane(
                ActionLanes.PLAYER_INTERACTION
        );

        registerLane(
                ActionLanes.WORLD_MUTATION
        );

        registerLane(
                ActionLanes.SYSTEM
        );

        registerInternalAction(
                new MessageAction(
                        textResolver
                ),

                new ActionBarAction(
                        textResolver
                ),

                new ConsoleAction(
                        textResolver
                ),

                new ChatAction(
                        textResolver
                ),

                new CloseMenuAction(),

                new PlaySoundAction(
                        textResolver
                ),

                new MenuAction(
                        textResolver
                ),

                new PlayerCommandAction(
                        textResolver
                ),

                new CooldownAction(
                        cooldowns
                ),

                new CreatePacketEntityAction(packetEntities),
                new SetPacketEntityAction(packetEntities),
                new DestroyPacketEntityAction(packetEntities),
                new ParticleAction(packetEntities),
                new PlayVisualEffectAction(packetEntities),
                new SetTemporaryVariableAction(),
                new ClearTemporaryVariableAction(),

                new ServerAction(
                        serverTransfers,
                        textResolver
                )
        );
    }

    @Override
    public void initialize() {
        if (
                !initialized.compareAndSet(
                        false,
                        true
                )
        ) {
            return;
        }

        packetEntities.start();

        dispatcher.start();

        serverTransfers.start();
    }

    public void registerInternalAction(
            Action... actions
    ) {
        if (
                actions == null ||
                        actions.length == 0
        ) {
            return;
        }

        for (Action action : actions) {
            if (action == null) {
                continue;
            }

            registry.register(
                    action
            );

            internalActions.add(
                    normalize(
                            action.id()
                    )
            );
        }
    }

    public void registerAction(
            Action... actions
    ) {
        if (
            actions == null ||
            actions.length == 0
        ) {
            return;
        }

        for (Action action : actions) {
            if (action == null) {
                continue;
            }

            registry.register(
                    action
            );

            externalActions.add(
                    normalize(
                            action.id()
                    )
            );
        }
    }

    public Action unregisterAction(
            String id
    ) {
        String normalized =
                normalize(
                        id
                );

        if (
                internalActions.contains(
                        normalized
                )
        ) {
            throw new IllegalArgumentException(
                    "Internal action '"
                            + id
                            + "' cannot be unregistered"
            );
        }

        externalActions.remove(
                normalized
        );

        return registry.unregister(
                id
        );
    }

    public void clearExternalActions() {
        for (
                String id :
                new HashSet<>(
                        externalActions
                )
        ) {
            registry.unregister(
                    id
            );
        }

        externalActions.clear();
    }

    public List<Action> getActions() {
        return internalActions
                .stream()
                .map(
                        registry::find
                )
                .flatMap(
                        Optional::stream
                )
                .toList();
    }

    public List<Action> getExternalActions() {
        return externalActions
                .stream()
                .map(
                        registry::find
                )
                .flatMap(
                        Optional::stream
                )
                .toList();
    }

    public ActionRegistry getRegistry() {
        return registry;
    }

    public void registerLane(
            ExecutionLane lane
    ) {
        dispatcher.registerLane(
                lane
        );
    }

    /**
     * Warm and convert immutable skull textures off the animation hot path.
     * Call after initialize(), while the server is accepting main-thread work,
     * and await the returned future before allowing actions to execute.
     */
    public CompletableFuture<Void> preloadSkulls(String... skins) {
        if (skins == null || skins.length == 0) return CompletableFuture.completedFuture(null);
        CompletableFuture<?>[] loads = java.util.Arrays.stream(skins)
                .filter(java.util.Objects::nonNull)
                .map(skin -> packetEntities.textures().preload(skin, mainThread))
                .toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(loads);
    }

    public ActionPlan compile(
            Collection<String> actions
    ) {
        return compiler.compile(
                actions
        );
    }

    public ActionPlan compile(
            String action
    ) {
        return compiler.compile(
                action
        );
    }

    public ActionPlan compileInline(
            String actions
    ) {
        return compiler.compileInline(
                actions
        );
    }

    /** Compile a UTF-8 .actions file (includes and repeat expansion are compile-time). */
    public ActionPlan compile(Path file) {
        return compiler.compile(ActionScriptLoader.load(file));
    }

    /** Automatic static-skull warm-up. This future completes only when all resources are ready. */
    public CompletableFuture<PreparedActionPlan> prepare(ActionPlan plan) {
        java.util.Objects.requireNonNull(plan, "plan");
        return preloadSkulls(plan.staticSkulls().toArray(String[]::new))
                .thenApply(ignored -> new PreparedActionPlan(this, plan));
    }

    public CompletableFuture<PreparedActionPlan> prepare(Path script) {
        // Filesystem I/O and repeat expansion can be expensive; do not run on
        // Paper's main thread when a program is loaded or hot-reloaded.
        return CompletableFuture.supplyAsync(() -> compile(script), executor)
                .thenCompose(this::prepare);
    }

    public CompletableFuture<PreparedActionPlan> prepare(File file) {
        return prepare(file.toPath());
    }

    public CompletableFuture<PreparedActionPlan> prepare(Collection<String> lines) {
        return CompletableFuture.supplyAsync(() -> compile(lines), executor)
                .thenCompose(this::prepare);
    }

    /**
     * Compile all .actions files directly in one directory and preload their
     * static skulls. Publication is atomic: if any preparation fails, the
     * aggregate future fails and no partial map is returned. No file watcher.
     */
    public CompletableFuture<java.util.Map<String, PreparedActionPlan>> prepareDirectory(Path directory) {
        java.util.Objects.requireNonNull(directory, "directory");
        List<Path> files;
        try (var stream = java.nio.file.Files.list(directory)) {
            files = stream.filter(java.nio.file.Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".actions"))
                    .sorted()
                    .limit(129)
                    .toList();
        } catch (java.io.IOException failure) {
            return CompletableFuture.failedFuture(failure);
        }
        if (files.size() > 128) return CompletableFuture.failedFuture(
                new IllegalArgumentException("Too many .actions files in directory (128)"));
        java.util.Map<String, CompletableFuture<PreparedActionPlan>> pending = new java.util.LinkedHashMap<>();
        try {
            for (Path file : files) {
                String filename = file.getFileName().toString();
                pending.put(filename.substring(0, filename.length() - ".actions".length()), prepare(file));
            }
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
        return CompletableFuture.allOf(pending.values().toArray(CompletableFuture[]::new))
                .thenApply(ignored -> {
                    java.util.Map<String, PreparedActionPlan> programs = new java.util.LinkedHashMap<>();
                    pending.forEach((name, future) -> programs.put(name, future.join()));
                    return java.util.Map.copyOf(programs);
                });
    }

    /**
     * Resolve dynamic skin names off the calling thread, then asynchronously
     * load and convert them before dispatch. Does not block Paper's main thread.
     */
    public CompletableFuture<Void> prepareSkullsForInvocation(ActionPlan plan, ExecutionContext context) {
        java.util.Objects.requireNonNull(plan, "plan");
        java.util.Objects.requireNonNull(context, "context");
        if (plan.dynamicSkulls().isEmpty()) return CompletableFuture.completedFuture(null);
        return CompletableFuture.supplyAsync(() -> {
            Set<String> skins = new HashSet<>();
            for (var reference : plan.dynamicSkulls()) {
                context.cancellation().throwIfCancelled();
                try {
                    String skin = reference.resolve(context);
                    if (skin == null || skin.isBlank())
                        throw new IllegalArgumentException("Dynamic skull expression resolved to empty skin");
                    skins.add(skin);
                } catch (Exception failure) {
                    throw new java.util.concurrent.CompletionException(
                            "Unable to resolve dynamic skull before execution", failure);
                }
            }
            if (skins.size() > 128)
                throw new IllegalArgumentException("Too many unique dynamic skulls per invocation");
            return skins;
        }, executor).thenCompose(skins -> preloadSkulls(skins.toArray(String[]::new)));
    }

    /**
     * Pre-evaluate eligible visual packet instructions on the worker pool,
     * preserving the original order for any stateful/context-mutating Actions.
     * Dynamic skins must have completed loading first.
     */
    public CompletableFuture<ActionPlan> stageInvocation(ActionPlan plan, ExecutionContext context) {
        if (!preparationSlots.tryAcquire()) {
            return CompletableFuture.failedFuture(new RejectedExecutionException(
                    "Too many concurrent ActionPlan preparations (64)"));
        }
        try {
            return prepareSkullsForInvocation(plan, context)
                    .thenCompose(ignored -> CompletableFuture.supplyAsync(() -> {
                        try {
                            return plan.stage(context);
                        } catch (Exception error) {
                            throw new java.util.concurrent.CompletionException(error);
                        }
                    }, executor))
                    .whenComplete((result, failure) -> preparationSlots.release());
        } catch (RuntimeException failure) {
            preparationSlots.release();
            throw failure;
        }
    }

    /** Do not submit the plan until both static and invocation-dependent skulls are ready. */
    public CompletableFuture<ActionExecutionResult> execute(
            PreparedActionPlan prepared, ExecutionContext context, ActionExecutionOptions options) {
        java.util.Objects.requireNonNull(prepared);
        java.util.Objects.requireNonNull(context);
        java.util.Objects.requireNonNull(options);
        return prepared.prepareInvocation(context)
                .thenCompose(frozen -> dispatcher.submit(frozen, context, options));
    }

    public CompletableFuture<ActionExecutionResult> execute(
            PreparedActionPlan prepared, ExecutionContext context) {
        return execute(prepared, context, ActionExecutionOptions.lane(ActionLanes.SYSTEM));
    }

    public CompletableFuture<ActionExecutionResult> executeForPlayer(
            PreparedActionPlan prepared, ExecutionContext context, UUID playerId) {
        return execute(prepared, context,
                ActionExecutionOptions.lane(ActionLanes.PLAYER_INTERACTION)
                        .serializedBy(playerId.toString()));
    }

    public ExecutionContext.Builder context() {
        return ExecutionContext.builder(
                mainThread
        );
    }

    public ExecutionContext.Builder context(
            Player player
    ) {
        return context()
                .player(
                        player
                );
    }

    public CompletableFuture<ActionExecutionResult> execute(
            ActionPlan plan,
            ExecutionContext context,
            ActionExecutionOptions options
    ) {
        return dispatcher.submit(
                plan,
                context,
                options
        );
    }

    public CompletableFuture<ActionExecutionResult> execute(
            ActionPlan plan,
            ExecutionContext context,
            ExecutionLane lane
    ) {
        return execute(
                plan,
                context,
                ActionExecutionOptions.lane(
                        lane
                )
        );
    }

    public CompletableFuture<ActionExecutionResult> execute(
            ActionPlan plan,
            ExecutionContext context
    ) {
        return execute(
                plan,
                context,
                ActionLanes.SYSTEM
        );
    }

    public CompletableFuture<ActionExecutionResult> executeForPlayer(
            ActionPlan plan,
            ExecutionContext context,
            UUID playerId
    ) {
        return execute(
                plan,
                context,
                ActionExecutionOptions
                        .lane(
                                ActionLanes.PLAYER_INTERACTION
                        )
                        .serializedBy(
                                playerId.toString()
                        )
        );
    }

    public CompletableFuture<ActionExecutionResult> executeForPlayer(
            ActionPlan plan,
            ExecutionContext context,
            UUID playerId,
            String coalesceKey
    ) {
        return execute(
                plan,
                context,
                ActionExecutionOptions
                        .lane(
                                ActionLanes.PLAYER_INTERACTION
                        )
                        .serializedBy(
                                playerId.toString()
                        )
                        .coalesceBy(
                                coalesceKey
                        )
        );
    }

    public CompletableFuture<ActionExecutionResult> executeWorldMutation(
            ActionPlan plan,
            ExecutionContext context
    ) {
        return execute(
                plan,
                context,
                ActionLanes.WORLD_MUTATION
        );
    }


    /**
     * Resolves dynamic text used by RuntimeValueCompiler.
     * <br>
     * Resolution order:
     * <br>
     * 1. Meteor execution variables/context.
     * 2. PlaceholderAPI, when a player is available.
     * <br>
     * PlaceholderAPI resolution is performed through waitSyncPlayer()
     * because third-party PlaceholderAPI expansions cannot generally be
     * assumed to be async-safe.
     */
    private String resolveRuntimeText(
            ExecutionContext context,
            String input
    ) {
        if (input == null) {
            return "";
        }

        context
                .cancellation()
                .throwIfCancelled();

        /*
         * First resolve Meteor-owned values.
         *
         * Examples:
         *
         * <player>
         * <player_name>
         * {inventoryId}
         * <itemId>
         */
        String resolved =
                textResolver.resolveContext(
                        context,
                        input
                );

        /*
         * Avoid a main-thread jump when the string obviously
         * contains no PlaceholderAPI-style expression.
         */
        if (!containsPlaceholderExpression(resolved)) {
            return resolved;
        }

        /*
         * PlaceholderAPI values such as:
         *
         * %player_x%
         * %player_y%
         * %player_world%
         *
         * require an actual player.
         */
        if (
                !context.contains(
                        ContextKeys.PLAYER_ID
                )
        ) {
            return resolved;
        }

        String placeholderResolved =
                context.waitSyncPlayer(
                        player ->
                                textResolver.resolvePlaceholders(
                                        player,
                                        resolved
                                )
                );

        context.cancellation().throwIfCancelled();

        /*
         * The player may have disconnected between scheduling
         * and the main-thread lookup.
         */
        return placeholderResolved == null
                ? resolved
                : placeholderResolved;
    }

    /**
     * Cheap detection before performing a main-thread bridge.
     * <br><br>
     * We require two '%' characters so strings such as:
     * <br>
     * "100%"
     * <br><br>
     * don't trigger PlaceholderAPI work.
     */
    private boolean containsPlaceholderExpression(String input) {
        if (input == null || input.isEmpty()) {
            return false;
        }

        int start = input.indexOf('%');

        if (start < 0) {
            return false;
        }

        int end = input.indexOf('%', start + 1);

        return end > start + 1;
    }

    public MainThreadBridge getMainThreadBridge() {
        return mainThread;
    }

    public PacketEntityService getPacketEntityService() {
        return packetEntities;
    }

    public CooldownService getCooldownService() {
        return cooldowns;
    }

    public RuntimeValueCompiler getRuntimeValueCompiler() {
        return runtimeValues;
    }

    public ExecutionTextResolver getTextResolver() {
        return textResolver;
    }

    @Override
    public void reload() {
        /*
         * ActionService is runtime infrastructure.
         *
         * Existing compiled plans remain immutable.
         *
         * Menu/inventory/configuration reloads simply compile
         * and publish new ActionPlans.
         *
         * The RuntimeValueCompiler itself has no mutable
         * configuration to reload.
         */
    }

    @Override
    public void shutdown() {
        if (
                !initialized.compareAndSet(
                        true,
                        false
                )
        ) {
            return;
        }

        packetEntities.shutdown();

        serverTransfers.shutdown();

        dispatcher.shutdown();

        cooldowns.clear();

        executor.shutdownNow();
    }

    @Override
    public boolean isPersistent() {
        return true;
    }


    private String normalize(String id) {
        if (id == null) {
            throw new IllegalArgumentException("Action id cannot be null");
        }

        return id.trim().toLowerCase(Locale.ROOT);
    }
}