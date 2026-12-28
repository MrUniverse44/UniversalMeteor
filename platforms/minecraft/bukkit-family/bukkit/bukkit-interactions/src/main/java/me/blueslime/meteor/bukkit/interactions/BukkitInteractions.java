package me.blueslime.meteor.bukkit.interactions;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.bukkit.items.BukkitItems;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import java.util.*;
import java.util.function.*;
import java.util.logging.*;

/** Protected managed-item events with explicit hand, condition and denial plan. */
public final class BukkitInteractions implements Listener, AutoCloseable {
    public enum Trigger {
        ANY,
        LEFT,
        RIGHT,
        SHIFT_LEFT,
        SHIFT_RIGHT,
        ENTITY_INTERACT
    }

    /**
     * Only exact configured hands are dispatched. A managed stack can never perform its vanilla
     * effect, regardless of whether the condition passes.
     */
    public record Rule(
        Trigger trigger,
        Predicate<ActionContext> condition,
        ActionPlan plan,
        ActionPlan deniedPlan,
        EquipmentSlot hand,
        InteractionGate.AirCancellation airCancellation
    ) {
        public Rule {
            Objects.requireNonNull(trigger);
            Objects.requireNonNull(condition);
            Objects.requireNonNull(plan);
            Objects.requireNonNull(deniedPlan);
            Objects.requireNonNull(airCancellation);
            if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) {
                throw new IllegalArgumentException("Interaction hand");
            }
        }

        /**
         * Compatibility constructor: unprotected managed world effects are intentionally rejected.
         */
        public Rule(
            Trigger trigger,
            Predicate<ActionContext> condition,
            ActionPlan plan,
            boolean cancelNative
        ) {
            this(
                trigger,
                condition,
                plan,
                ActionPlan.empty(),
                EquipmentSlot.HAND,
                InteractionGate.AirCancellation.DENY
            );
            if (!cancelNative) {
                throw new IllegalArgumentException(
                    "Managed items require protected native interactions"
                );
            }
        }

        public Rule allowCancelledAir() {
            return new Rule(
                trigger,
                condition,
                plan,
                deniedPlan,
                hand,
                InteractionGate.AirCancellation.ALLOW_AIR_CUSTOM_ACTION
            );
        }
    }

    @FunctionalInterface
    public interface Ownership {
        boolean owns(Player player, BukkitItems.Identity mark, EquipmentSlot hand);
    }

    /** Observer is invoked on completion thread. Must never access native Player objects. */
    public record Dispatch(
        UUID player,
        NamespacedKey item,
        Trigger trigger,
        boolean denied,
        ActionExecution.Outcome outcome
    ) {}

    private final BukkitItems items;
    private final ActionEngine engine;
    private final Function<Player, ActionContext> capture;
    private final Ownership ownership;
    private final Consumer<Dispatch> outcomes;
    private volatile Map<NamespacedKey, List<Rule>> rules = Map.of();

    public BukkitInteractions(
        BukkitItems items,
        ActionEngine engine,
        Function<Player, ActionContext> capture,
        Ownership ownership,
        Consumer<Dispatch> outcomes
    ) {
        this.items = Objects.requireNonNull(items);
        this.engine = Objects.requireNonNull(engine);
        this.capture = Objects.requireNonNull(capture);
        this.ownership = Objects.requireNonNull(ownership);
        this.outcomes = Objects.requireNonNull(outcomes);
    }

    public BukkitInteractions(
        BukkitItems items,
        ActionEngine engine,
        Function<Player, ActionContext> capture,
        Ownership ownership
    ) {
        this(items, engine, capture, ownership, BukkitInteractions::logFailure);
    }

    /** Deprecated coarse owner adapter. Prefer exact hand-slot ownership. */
    @Deprecated
    public BukkitInteractions(
        BukkitItems items,
        ActionEngine engine,
        Function<Player, ActionContext> capture,
        BiPredicate<Player, BukkitItems.Identity> ownership
    ) {
        this(items, engine, capture, (p, i, h) -> h == EquipmentSlot.HAND && ownership.test(p, i));
    }

    private static void logFailure(Dispatch dispatch) {
        if (dispatch.outcome.state() != ActionExecution.State.COMPLETED
            && dispatch.outcome.state() != ActionExecution.State.STOPPED) {
            Logger.getLogger(BukkitInteractions.class.getName())
                .log(
                    Level.WARNING,
                    "Managed interaction "
                        + dispatch.item()
                        + " ended "
                        + dispatch.outcome.state(),
                    dispatch.outcome.failure().orElse(null)
                );
        }
    }

    public void replace(Map<NamespacedKey, List<Rule>> next) {
        var copy = new HashMap<NamespacedKey, List<Rule>>();
        next.forEach(
            (k, v) -> {
                var list = List.copyOf(v);
                if (list.size() > 128) {
                    throw new IllegalArgumentException("Rule limit");
                }
                copy.put(k, list);
            }
        );
        rules = Map.copyOf(copy);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void interact(PlayerInteractEvent event) {
        var identity = items.identity(event.getItem());
        if (identity.isEmpty()) {
            return;
        }
        boolean cancelled = event.isCancelled() || event.useItemInHand() == Event.Result.DENY;
        boolean air = event.getAction() == org.bukkit.event.block.Action.LEFT_CLICK_AIR
            || event.getAction() == org.bukkit.event.block.Action.RIGHT_CLICK_AIR;
        // Deny both native uses before any condition, including stale/unhandled marks.
        event.setUseInteractedBlock(Event.Result.DENY);
        event.setUseItemInHand(Event.Result.DENY);
        event.setCancelled(true);
        var player = event.getPlayer();
        var hand = event.getHand();
        boolean shift = player.isSneaking();
        Trigger trigger = switch (event.getAction()) {
        case LEFT_CLICK_AIR, LEFT_CLICK_BLOCK ->
            shift ? Trigger.SHIFT_LEFT : Trigger.LEFT;
        case RIGHT_CLICK_AIR, RIGHT_CLICK_BLOCK ->
            shift ? Trigger.SHIFT_RIGHT : Trigger.RIGHT;
        default -> null;
        };
        if (trigger != null) {
            dispatch(player, identity.orElseThrow(), hand, trigger, cancelled, air);
        }
    }

    // PlayerInteractAtEntityEvent has a separate handler list. Guard both and
    // dispatch ordinary right-click trigger once via PlayerInteractEntityEvent.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void entity(PlayerInteractEntityEvent event) {
        var player = event.getPlayer();
        var hand = event.getHand();
        var stack = hand == EquipmentSlot.OFF_HAND
            ? player.getInventory().getItemInOffHand()
            : player.getInventory().getItemInMainHand();
        var marked = items.identity(stack);
        if (marked.isEmpty()) {
            return;
        }
        boolean prior = event.isCancelled();
        event.setCancelled(true);
        if (!(event instanceof PlayerInteractAtEntityEvent)) {
            dispatch(player, marked.orElseThrow(), hand, Trigger.ENTITY_INTERACT, prior, false);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void entityAt(PlayerInteractAtEntityEvent event) {
        var hand = event.getHand();
        var inv = event.getPlayer().getInventory();
        if (items.identity(
            hand == EquipmentSlot.OFF_HAND
                ? inv.getItemInOffHand()
                : inv.getItemInMainHand()
        )
            .isPresent()) {
            event.setCancelled(true);
        }
    }

    private void dispatch(
        Player player,
        BukkitItems.Identity mark,
        EquipmentSlot hand,
        Trigger trigger,
        boolean cancelled,
        boolean air
    ) {
        if (hand == null || !ownership.owns(player, mark, hand)) {
            return;
        }
        var configured = rules.getOrDefault(mark.item(), List.of());
        // Exact triggers take precedence over ANY. No native object leaves this method.
        var matched = configured.stream()
            .filter(
                r -> r.hand() == hand
                    && (r.trigger() == trigger
                        || r.trigger() == Trigger.ANY)
            )
            .filter(
                r -> InteractionGate.allowCustom(
                    true,
                    true,
                    cancelled,
                    air,
                    r.airCancellation()
                )
            )
            .toList();
        if (matched.isEmpty()) {
            return;
        }
        boolean exact = matched.stream().anyMatch(r -> r.trigger() == trigger);
        var chosen = matched.stream().filter(r -> !exact || r.trigger() == trigger).toList();
        var id = player.getUniqueId();
        try {
            ActionContext ctx = capture.apply(player);
            for (var rule : chosen) {
                if (rule.condition().test(ctx)) {
                    execute(id, mark.item(), trigger, false, rule.plan(), ctx);
                    return;
                }
            }
            for (var rule : chosen) {
                if (!rule.deniedPlan().steps().isEmpty()) {
                    execute(id, mark.item(), trigger, true, rule.deniedPlan(), ctx);
                    return;
                }
            }
        } catch (RuntimeException failure) {
            outcomes.accept(
                new Dispatch(
                    id,
                    mark.item(),
                    trigger,
                    false,
                    new ActionExecution.Outcome(
                        ActionExecution.State.FAILED,
                        0,
                        0,
                        Optional.of(failure)
                    )
                )
            );
        }
    }

    private void execute(
        UUID player,
        NamespacedKey item,
        Trigger trigger,
        boolean denied,
        ActionPlan plan,
        ActionContext context
    ) {
        engine.execute(plan, context)
            .result()
            .whenComplete(
                (result, error) -> {
                    var outcome = error != null
                        ? new ActionExecution.Outcome(
                            ActionExecution.State.FAILED,
                            0,
                            0,
                            Optional.of(error)
                        )
                        : result;
                    outcomes.accept(new Dispatch(player, item, trigger, denied, outcome));
                }
            );
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        engine.cancelPlayer(event.getPlayer().getUniqueId());
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        rules = Map.of();
    }
}
