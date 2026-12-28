package me.blueslime.meteor.hytale.proxy;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.runtime.*;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import me.blueslime.meteor.platforms.runtime.host.*;
import ru.hytalemodding.lineage.api.mod.*;
import ru.hytalemodding.lineage.api.command.*;
import ru.hytalemodding.lineage.api.player.ProxyPlayer;
import java.util.*;
import java.util.function.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import ru.hytalemodding.lineage.api.schedule.TaskHandle;

/** Native Lineage command gateway, permission checker and neutral generation registry. */
final class LineageCommands implements HostFeature.Session {
    static final NamespacedKey ID = NamespacedKey.parse("meteor:lineage-commands");
    private final ModContext mod;
    private final HostContext context;
    private final LineagePresence presence;
    private final CommandRuntime runtime;
    private final Function<CommandSender, Optional<ProxyPlayer>> resolver;
    private final BooleanSupplier caller;
    private RegistrationHandle<CommandService> registration;
    private Command nativeCommand;
    private volatile boolean active;
    private final ReentrantReadWriteLock repliesGate = new ReentrantReadWriteLock();
    private final Set<Pending> pending = ConcurrentHashMap.newKeySet();

    private final class Pending {
        private final AtomicReference<Runnable> work;
        private volatile TaskHandle handle;

        Pending(Runnable work) {
            this.work = new AtomicReference<>(work);
        }

        void run() {
            var value = work.getAndSet(null);
            try {
                if (value != null) {
                    value.run();
                }
            } finally {
                pending.remove(this);
            }
        }

        void cancel() {
            work.set(null);
            var task = handle;
            if (task != null) {
                task.cancel();
            }
            pending.remove(this);
        }

        void handle(TaskHandle value) {
            handle = value;
            if (work.get() == null) {
                value.cancel();
            }
        }
    }

    private LineageCommands(
        ModContext mod,
        HostContext context,
        BooleanSupplier caller,
        Function<CommandSender, Optional<ProxyPlayer>> resolver
    ) {
        this.mod = mod;
        this.context = context;
        this.caller = caller;
        this.resolver = resolver;
        presence = context.services().find(LineagePresence.class).orElseThrow();
        runtime = new CommandRuntime(
            context.scheduler(),
            CommandLimits.defaults(),
            error -> context.logger().error("Lineage command failed", error)
        );
    }

    static HostFeature feature(
        ModContext mod,
        BooleanSupplier caller,
        Function<CommandSender, Optional<ProxyPlayer>> resolver
    ) {
        return HostFeature.of(
            ID,
            context -> new LineageCommands(mod, context, caller, resolver),
            LineagePresence.ID
        );
    }

    @Override
    public void start() {
        if (!mod.getCapabilities()
            .containsAll(Set.of(ModCapability.COMMANDS, ModCapability.PERMISSIONS))) {
            throw new SecurityException("Lineage command/permission grants required");
        }
        var registry = mod.getCommandRegistry();
        if (registry.get("meteor") != null) {
            throw new IllegalStateException("Lineage command label conflict: meteor");
        }
        registration = context.services().register(CommandService.class, runtime);
        active = true;
        nativeCommand = new Command() {
            public String getName() {
                return "meteor";
            }

            public List<String> getAliases() {
                return List.of();
            }

            public String getDescription() {
                return "Meteor command gateway";
            }

            public String getUsage() {
                return "meteor <command>";
            }

            public String getPermission() {
                return null;
            }

            public Set<CommandFlag> getFlags() {
                return Set.of();
            }

            public void execute(ru.hytalemodding.lineage.api.command.CommandContext ctx) {
                var source = new Source(ctx.getSender());
                if (!source.isCurrent()) {
                    return;
                }
                String input = tail(ctx.getInput());
                if (input.isBlank()) {
                    source.reply(CommandResult.success("Usage: /meteor <Meteor command>"));
                    return;
                }
                runtime.dispatch(source, input)
                    .whenComplete(
                        (result, error) -> {
                            if (error != null) {
                                source.reply(
                                    CommandResult.of(
                                        CommandStatus.FAILED,
                                        "Command failed."
                                    )
                                );
                            } else {
                                source.reply(result);
                            }
                        }
                    );
            }

            public List<String> suggest(
                ru.hytalemodding.lineage.api.command.CommandContext ctx
            ) {
                var source = new Source(ctx.getSender());
                if (!source.isCurrent()) {
                    return List.of();
                }
                String input = tail(ctx.getInput());
                int start = input.lastIndexOf(' ') + 1;
                return runtime.suggest(source, input).stream()
                    .filter(s -> s.start() == start && s.end() == input.length())
                    .map(CommandSuggestion::replacement)
                    .toList();
            }
        };
        registry.register(nativeCommand);
    }

    static String tail(String raw) {
        String value = Objects.requireNonNull(raw).stripLeading();
        if (value.startsWith("/")) {
            value = value.substring(1);
        }
        int i = 0;
        while (i < value.length() && !Character.isWhitespace(value.charAt(i))) {
            i++;
        }
        var root = value.substring(0, i).toLowerCase(Locale.ROOT);
        return root.equals("meteor") || root.endsWith(":meteor")
            ? value.substring(i).stripLeading()
            : value;
    }

    private final class Source implements CommandSource {
        private final CommandSender sender;
        private final ProxyPlayer player;
        private final UUID session;
        private final Thread admission = Thread.currentThread();

        Source(CommandSender sender) {
            this.sender = Objects.requireNonNull(sender);
            player = sender.getType() == SenderType.PLAYER
                ? resolver.apply(sender).orElse(null)
                : null;
            session = player == null
                ? null
                : presence.session(player)
                    .map(LineagePresence.Player::session)
                    .orElse(null);
        }

        public String identity() {
            return player == null ? sender.getName() : player.getId().toString();
        }

        public Kind kind() {
            return switch (sender.getType()) {
            case PLAYER -> Kind.PLAYER;
            case CONSOLE -> Kind.CONSOLE;
            case SYSTEM -> Kind.OTHER;
            };
        }

        public boolean isCurrent() {
            return active
                && (kind() == Kind.PLAYER
                    ? player != null
                        && session != null
                        && presence.current(player.getId(), session)
                            .filter(p -> p == player)
                            .isPresent()
                    : kind() == Kind.CONSOLE);
        }

        public boolean hasPermission(String permission) {
            return isCurrent()
                && (Thread.currentThread() == admission || caller.getAsBoolean())
                && mod.getPermissionChecker().hasPermission(sender, permission);
        }

        public Optional<ExecutionTarget> affinity() {
            return Optional.of(ExecutionTarget.async());
        }

        void reply(CommandResult result) {
            Runnable send = () -> {
                repliesGate.readLock().lock();
                try {
                    if (isCurrent()) {
                        result.messages().forEach(sender::sendMessage);
                        if (!result.usage().isBlank()) {
                            sender.sendMessage("Usage: " + result.usage());
                        }
                    }
                } finally {
                    repliesGate.readLock().unlock();
                }
            };
            if (Thread.currentThread() == admission || caller.getAsBoolean()) {
                send.run();
            } else if (mod.getCapabilities().contains(ModCapability.SCHEDULER)) {
                repliesGate.readLock().lock();
                try {
                    if (!active) {
                        return;
                    }
                    if (pending.size() >= 256) {
                        context.logger().warn("Lineage reply queue limit");
                        return;
                    }
                    var task = new Pending(send);
                    pending.add(task);
                    try {
                        task.handle(mod.getScheduler().runSync(task::run));
                    } catch (RuntimeException error) {
                        task.cancel();
                        context.logger().warn("Lineage reply rejected", error);
                    }
                } finally {
                    repliesGate.readLock().unlock();
                }
            } else if (active) {
                context.logger().warn("Lineage asynchronous reply needs native scheduler grant");
            }
        }
    }

    @Override
    public void quiesce() {
        active = false;
        var registry = mod.getCommandRegistry();
        String key = mod.getModInfo().getId() + ":meteor";
        // Do not remove an unrelated replacement. The public API supports named unregister.
        if (registry.get(key) == nativeCommand) {
            registry.unregister(key);
        }
        if (registry.get("meteor") == nativeCommand) {
            registry.unregister("meteor");
        }
        runtime.close();
        try {
            if (!repliesGate
                .writeLock()
                .tryLock(context.options().drainTimeout().toNanos(), TimeUnit.NANOSECONDS)) {
                throw new IllegalStateException("Lineage command replies still active");
            }
            try {
                for (var task : List.copyOf(pending)) {
                    task.cancel();
                }
            } finally {
                repliesGate.writeLock().unlock();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                "Lineage command reply retirement interrupted",
                interrupted
            );
        }
    }

    @Override
    public void close() {
        quiesce();
        if (registration != null) {
            registration.close();
        }
    }
}
