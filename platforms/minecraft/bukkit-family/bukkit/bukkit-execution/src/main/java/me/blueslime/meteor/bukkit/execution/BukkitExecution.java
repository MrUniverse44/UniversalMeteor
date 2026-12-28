package me.blueslime.meteor.bukkit.execution;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.expressions.api.Expression.Value;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.platforms.api.scheduler.*;
import org.bukkit.entity.Player;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** Native work is restricted to the adapter's exact affinity and the original player session. */
public final class BukkitExecution implements AutoCloseable {
    public static final String SESSION = "meteor.session";
    private final boolean classicRetiredCleanup;
    private final Predicate<Player> directAffinity;
    private final PlatformScheduler scheduler;
    private final SchedulerScope scope;
    private final PlayerDirectory directory;
    private final Function<UUID, Optional<Player>> resolver;

    public BukkitExecution(
        PlatformScheduler scheduler,
        NamespacedKey owner,
        PlayerDirectory directory,
        Function<UUID, Optional<Player>> resolver
    ) {
        this(scheduler, owner, directory, resolver, false, p -> false);
    }

    public BukkitExecution(
        PlatformScheduler scheduler,
        NamespacedKey owner,
        PlayerDirectory directory,
        Function<UUID, Optional<Player>> resolver,
        Predicate<Player> directAffinity
    ) {
        this(scheduler, owner, directory, resolver, false, directAffinity);
    }

    private BukkitExecution(
        PlatformScheduler scheduler,
        NamespacedKey owner,
        PlayerDirectory directory,
        Function<UUID, Optional<Player>> resolver,
        boolean classicRetiredCleanup,
        Predicate<Player> directAffinity
    ) {
        this.classicRetiredCleanup = classicRetiredCleanup;
        this.directAffinity = Objects.requireNonNull(directAffinity);
        this.scheduler = Objects.requireNonNull(scheduler);
        scope = scheduler.openScope(owner);
        this.directory = Objects.requireNonNull(directory);
        this.resolver = Objects.requireNonNull(resolver);
    }

    public static BukkitExecution classic(
        org.bukkit.plugin.Plugin plugin,
        PlatformScheduler scheduler,
        NamespacedKey owner,
        PlayerDirectory directory
    ) {
        me.blueslime.meteor.bukkit.scheduler.BukkitSchedulers.requireClassic(plugin);
        return new BukkitExecution(
            scheduler,
            owner,
            directory,
            id -> Optional.ofNullable(plugin.getServer().getPlayer(id)),
            true,
            p -> false
        );
    }

    public ActionContext capture(
        Player player,
        Map<String, Value> variables,
        Set<String> permissions
    ) {
        UUID id = player.getUniqueId();
        if (!scheduler.isOn(ExecutionTarget.entity(id))) {
            throw new IllegalStateException("Player capture requires entity lane");
        }
        var snapshot = directory
            .find(new PlayerId(id))
            .orElseThrow(() -> new IllegalStateException("Missing player session"));
        var attrs = new HashMap<String, String>();
        attrs.put(SESSION, snapshot.session().toString());
        attrs.put("locale", snapshot.locale().toLanguageTag());
        attrs.put("name", snapshot.name());
        var l = player.getLocation();
        attrs.put("world", Objects.requireNonNull(l.getWorld()).getKey().toString());
        attrs.put("x", Double.toString(l.getX()));
        attrs.put("y", Double.toString(l.getY()));
        attrs.put("z", Double.toString(l.getZ()));
        attrs.put("yaw", Float.toString(l.getYaw()));
        attrs.put("pitch", Float.toString(l.getPitch()));
        permissions.forEach(
            p -> attrs.put("permission:" + p, Boolean.toString(player.hasPermission(p)))
        );
        return new ActionContext(Optional.of(id), variables, attrs);
    }

    public boolean ownsPlayerLane(Player player) {
        return directAffinity.test(player)
            || scheduler.isOn(ExecutionTarget.entity(player.getUniqueId()))
            || classicRetiredCleanup && scheduler.isOn(ExecutionTarget.global());
    }

    public void requirePlayerLane(Player player) {
        if (!ownsPlayerLane(player)) {
            throw new IllegalStateException("Player operation requires entity lane");
        }
    }

    public void requirePlayerLane(UUID id) {
        if (!scheduler.isOn(ExecutionTarget.entity(id))
            && !(classicRetiredCleanup && scheduler.isOn(ExecutionTarget.global()))) {
            throw new IllegalStateException("Player operation requires entity lane");
        }
    }

    public void check(ActionContext context) {
        context.check();
        context.player()
            .ifPresent(
                id -> {
                    String session = context.attributes().get(SESSION);
                    if (session == null
                        || directory
                            .find(new PlayerId(id))
                            .filter(p -> p.session().toString().equals(session))
                            .isEmpty()) {
                        throw new CancellationException("Player session retired");
                    }
                }
            );
    }

    public <T> CompletionStage<T> player(ActionContext context, Function<Player, T> body) {
        UUID id = context.requirePlayer();
        return scope.submit(
            ExecutionTarget.entity(id),
            token -> {
                token.checkpoint();
                check(context);
                return body.apply(
                    resolver.apply(id)
                        .filter(Player::isOnline)
                        .orElseThrow(
                            () -> new CancellationException(
                                "Player offline"
                            )
                        )
                );
            }
        )
            .result();
    }

    public <T> CompletionStage<T> global(ActionContext context, Supplier<T> body) {
        return scope.submit(
            ExecutionTarget.global(),
            token -> {
                token.checkpoint();
                check(context);
                return body.get();
            }
        )
            .result();
    }

    public <T> ScheduledTask<T> later(ActionContext context, long ticks, Function<Player, T> body) {
        UUID id = context.requirePlayer();
        return scope.schedule(
            ExecutionTarget.entity(id),
            ScheduleDelay.ticks(ticks),
            token -> {
                token.checkpoint();
                check(context);
                return body.apply(
                    resolver.apply(id)
                        .filter(Player::isOnline)
                        .orElseThrow(
                            () -> new CancellationException("Player offline")
                        )
                );
            }
        );
    }

    @Override
    public void close() {
        scope.close();
    }
}
