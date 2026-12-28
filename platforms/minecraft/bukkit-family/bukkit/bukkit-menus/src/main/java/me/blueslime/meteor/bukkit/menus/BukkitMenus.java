package me.blueslime.meteor.bukkit.menus;

import me.blueslime.meteor.minecraft.ui.api.MenuDefinition;
import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.bukkit.actions.BukkitActions;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.bukkit.items.BukkitItems;
import me.blueslime.meteor.bukkit.ui.ProtectedTopInventory;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.text.legacy.LegacyText;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.*;
import java.util.*;
import java.util.function.*;
import java.util.logging.*;

/** Protected menus with native acceptance, generation fencing and observable lifecycle actions. */
public final class BukkitMenus implements BukkitActions.MenuPort, Listener, AutoCloseable {
    public enum Status {
        OPENED,
        DENIED,
        NOT_FOUND,
        BUSY,
        CANCELLED,
        FAILED
    }

    public enum Phase {
        OPEN,
        OPEN_DENIED,
        CLOSE,
        INTERACTION,
        INTERACTION_DENIED
    }

    public enum RefreshStatus {
        UPDATED,
        UNCHANGED,
        NOT_OPEN,
        DENIED,
        REOPEN_REQUIRED,
        CONFLICT
    }

    public record OpenResult(
        Status status,
        Optional<UUID> generation,
        Optional<Throwable> failure
    ) {
        public OpenResult {
            Objects.requireNonNull(status);
            Objects.requireNonNull(generation);
            Objects.requireNonNull(failure);
        }

        static OpenResult of(Status status) {
            return new OpenResult(status, Optional.empty(), Optional.empty());
        }
    }

    /** Observer runs on completion thread. No native Player references are supplied. */
    public record Dispatch(
        UUID player,
        NamespacedKey menu,
        Phase phase,
        ActionExecution.Outcome outcome
    ) {}

    private final me.blueslime.meteor.bukkit.ui.GameplayAdmission admission = new me.blueslime.meteor.bukkit.ui.GameplayAdmission();

    private static final class Holder implements ProtectedTopInventory {
        private Inventory inventory;
        final UUID owner;
        final UUID generation;

        Holder(UUID owner, UUID generation) {
            this.owner = owner;
            this.generation = generation;
        }

        @Override
        public Inventory getInventory() {
            return Objects.requireNonNull(inventory);
        }
    }

    // Mutable definition is published only after native diff commit. Holder and generation never
    // change.
    private static final class Open {
        MenuDefinition definition;
        final Holder holder;
        final String title;
        final MenuActionScope actions = new MenuActionScope();

        Open(MenuDefinition definition, Holder holder, String title) {
            this.definition = definition;
            this.holder = holder;
            this.title = title;
        }

        boolean visible(Inventory top) {
            return top == holder.inventory;
        }

        void track(UUID invocation, ActionExecution execution) {
            actions.track(invocation, execution);
        }

        void retire(UUID except) {
            actions.retire(except);
        }

        void retire() {
            retire(null);
        }
    }

    private final MenuSessions<Open> sessions = new MenuSessions<>();
    private final BukkitExecution execution;
    private final BukkitItems items;
    private final ActionEngine engine;
    private final Function<Player, ActionContext> capture;
    private final Consumer<Dispatch> outcomes;
    private final LegacyText text = new LegacyText(true);
    private volatile Map<NamespacedKey, MenuDefinition> menus = Map.of();

    public BukkitMenus(
        BukkitExecution execution,
        BukkitItems items,
        ActionEngine engine,
        Function<Player, ActionContext> capture
    ) {
        this(execution, items, engine, capture, BukkitMenus::logFailure);
    }

    public BukkitMenus(
        BukkitExecution execution,
        BukkitItems items,
        ActionEngine engine,
        Function<Player, ActionContext> capture,
        Consumer<Dispatch> outcomes
    ) {
        this.execution = Objects.requireNonNull(execution);
        this.items = Objects.requireNonNull(items);
        this.engine = Objects.requireNonNull(engine);
        this.capture = Objects.requireNonNull(capture);
        this.outcomes = Objects.requireNonNull(outcomes);
    }

    private static void logFailure(Dispatch dispatch) {
        if (dispatch.outcome.state() != ActionExecution.State.COMPLETED
            && dispatch.outcome.state() != ActionExecution.State.STOPPED) {
            Logger.getLogger(BukkitMenus.class.getName())
                .log(
                    Level.WARNING,
                    "Menu "
                        + dispatch.menu()
                        + " "
                        + dispatch.phase()
                        + " ended "
                        + dispatch.outcome.state(),
                    dispatch.outcome.failure().orElse(null)
                );
        }
    }

    public void replace(Collection<MenuDefinition> definitions) {
        var map = new HashMap<NamespacedKey, MenuDefinition>();
        for (var d : definitions) {
            if (map.putIfAbsent(d.id(), d) != null) {
                throw new IllegalArgumentException("Duplicate menu " + d.id());
            }
        }
        menus = Map.copyOf(map);
    }

    /** The action port surfaces a nonaccepted native open rather than silently claiming success. */
    @Override
    public NamespacedKey resolve(String menu) {
        if (menu.contains(":")) {
            return NamespacedKey.parse(menu);
        }
        var matches = menus.keySet().stream()
            .filter(id -> id.path().equals(menu.toLowerCase(Locale.ROOT)))
            .limit(2)
            .toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException("Missing or ambiguous unqualified menu " + menu);
        }
        return matches.getFirst();
    }

    @Override
    public void open(Player player, NamespacedKey id) {
        requireOpen(id, openResult(player, id));
    }

    // Context-aware menu action: the transition intentionally initiated by the
    // current action may continue that invocation after the old view retires.
    public void open(Player player, NamespacedKey id, ActionContext initiator) {
        requireOpen(id, openResult(player, id, initiator));
    }

    private static void requireOpen(NamespacedKey id, OpenResult result) {
        if (result.status() != Status.OPENED && result.status() != Status.DENIED) {
            throw new IllegalStateException(
                "Menu open " + result.status() + ": " + id,
                result.failure().orElse(null)
            );
        }
    }

    public OpenResult openResult(Player player, NamespacedKey id) {
        return openResult(player, id, null);
    }

    public java.util.concurrent.CompletionStage<Void> seal() {
        return admission.seal();
    }

    public Set<UUID> activePlayers() {
        return sessions.players();
    }

    public OpenResult openResult(Player player, NamespacedKey id, ActionContext initiator) {
        try (var lease = admission.enter()) {
            return openResultOwned(player, id, initiator);
        } catch (java.util.concurrent.RejectedExecutionException closed) {
            return OpenResult.of(Status.CANCELLED);
        }
    }

    private OpenResult openResultOwned(Player player, NamespacedKey id, ActionContext initiator) {
        UUID viewer = player.getUniqueId();
        execution.requirePlayerLane(player);
        if (initiator != null) {
            if (!viewer.equals(initiator.requirePlayer())) {
                throw new IllegalArgumentException("Menu initiator player mismatch");
            }
            execution.check(initiator);
        }
        if (sessions.opening(viewer)) {
            return OpenResult.of(Status.BUSY);
        }
        var definition = menus.get(id);
        if (definition == null) {
            return OpenResult.of(Status.NOT_FOUND);
        }
        ActionContext context;
        Open candidate;
        try {
            context = capture.apply(player);
            execution.check(context);
            // Re-evaluate authorization immediately on native lane, before building inventory.
            if (!definition.openCondition().test(context)) {
                dispatch(
                    viewer,
                    definition.id(),
                    Phase.OPEN_DENIED,
                    definition.onDenied(),
                    context
                );
                return OpenResult.of(Status.DENIED);
            }
            UUID generation = UUID.randomUUID();
            var holder = new Holder(viewer, generation);
            String title = text.render(definition.title().apply(context));
            var inventory = Bukkit.createInventory(holder, definition.rows() * 9, title);
            holder.inventory = inventory;
            prepare(definition, context, generation).forEach(inventory::setItem);
            candidate = new Open(definition, holder, title);
        } catch (RuntimeException failure) {
            return new OpenResult(Status.FAILED, Optional.empty(), Optional.of(failure));
        }
        var attempt = sessions.begin(viewer, candidate);
        if (attempt.isEmpty()) {
            return OpenResult.of(Status.BUSY);
        }
        RuntimeException failure = null;
        try {
            player.openInventory(candidate.holder.inventory);
        } catch (RuntimeException ex) {
            failure = ex;
        }
        // The returned view may be null or stale after synchronous events. Inspect actual top.
        Inventory visible = null;
        boolean visibilityKnown = false;
        try {
            visible = player.getOpenInventory().getTopInventory();
            visibilityKnown = true;
        } catch (RuntimeException ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }
        var result = sessions.finish(
            attempt.orElseThrow(),
            visibilityKnown && candidate.visible(visible),
            attempt.get().previous() != null
                && (!visibilityKnown || attempt.get().previous().visible(visible))
        );
        if (result.closed() != null) {
            result.closed().retire(initiator == null ? null : initiator.invocationId());
            closeHook(player, result.closed());
        }
        if (result.opened() != null) {
            dispatch(
                viewer,
                definition.id(),
                Phase.OPEN,
                definition.onOpen(),
                context,
                result.opened()
            );
        }
        if (result.accepted()) {
            return new OpenResult(
                Status.OPENED,
                Optional.of(candidate.holder.generation),
                Optional.ofNullable(failure)
            );
        }
        return new OpenResult(
            failure == null ? Status.CANCELLED : Status.FAILED,
            Optional.empty(),
            Optional.ofNullable(failure)
        );
    }

    private Map<Integer, ItemStack> prepare(
        MenuDefinition definition,
        ActionContext ctx,
        UUID generation
    ) {
        var result = new HashMap<Integer, ItemStack>();
        for (var entry : definition.buttons().entrySet()) {
            if (entry.getValue().visible().test(ctx)) {
                result.put(entry.getKey(), items.render(entry.getValue().item(), ctx, generation));
            }
        }
        return result;
    }

    /** Native-lane refresh of this exact session. A title/size change requires explicit reopen. */
    public RefreshStatus refresh(Player player) {
        try (var lease = admission.enter()) {
            return refreshOwned(player);
        } catch (java.util.concurrent.RejectedExecutionException closed) {
            return RefreshStatus.CONFLICT;
        }
    }

    private RefreshStatus refreshOwned(Player player) {
        UUID viewer = player.getUniqueId();
        execution.requirePlayerLane(player);
        if (sessions.opening(viewer)) {
            return RefreshStatus.CONFLICT;
        }
        var session = sessions.current(viewer).orElse(null);
        if (session == null || !session.visible(player.getOpenInventory().getTopInventory())) {
            return RefreshStatus.NOT_OPEN;
        }
        var next = menus.get(session.definition.id());
        var context = capture.apply(player);
        execution.check(context);
        if (next == null || !next.openCondition().test(context)) {
            close(player);
            if (next != null) {
                dispatch(viewer, next.id(), Phase.OPEN_DENIED, next.onDenied(), context);
            }
            return RefreshStatus.DENIED;
        }
        if (next.rows() != session.definition.rows()
            || !text.render(next.title().apply(context)).equals(session.title)) {
            return RefreshStatus.REOPEN_REQUIRED;
        }
        var desired = prepare(next, context, session.holder.generation);
        var inv = session.holder.inventory;
        var changes = new LinkedHashMap<Integer, ItemStack>();
        var previous = new HashMap<Integer, ItemStack>();
        for (int slot = 0; slot < inv.getSize(); slot++) {
            ItemStack current = inv.getItem(slot), want = desired.get(slot);
            if (current != null
                && !current.getType().isAir()
                && !items.identity(current)
                    .filter(mark -> mark.session().equals(session.holder.generation))
                    .isPresent()) {
                return RefreshStatus.CONFLICT;
            } // Never delete a foreign item another plugin placed in the menu.
            if (!Objects.equals(normalize(current), normalize(want))) {
                previous.put(slot, normalize(current));
                changes.put(slot, normalize(want));
            }
        }
        var attempted = new ArrayList<Integer>();
        try {
            for (var change : changes.entrySet()) {
                int slot = change.getKey();
                if (!Objects.equals(previous.get(slot), normalize(inv.getItem(slot)))) {
                    throw new IllegalStateException("Inventory changed");
                }
                attempted.add(slot);
                inv.setItem(slot, change.getValue());
                if (!Objects.equals(change.getValue(), normalize(inv.getItem(slot)))) {
                    throw new IllegalStateException("Menu write failed");
                }
            }
        } catch (RuntimeException failure) {
            for (int slot : attempted.reversed()) {
                try {
                    if (Objects.equals(normalize(inv.getItem(slot)), changes.get(slot))) {
                        inv.setItem(slot, previous.get(slot));
                    }
                } catch (RuntimeException rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            throw failure;
        }
        session.definition = next;
        return changes.isEmpty() ? RefreshStatus.UNCHANGED : RefreshStatus.UPDATED;
    }

    private static ItemStack normalize(ItemStack stack) {
        return stack == null || stack.getType().isAir() ? null : stack.clone();
    }

    @Override
    public void close(Player p) {
        closeView(p, true, null);
    }

    public void close(Player p, ActionContext initiator) {
        if (!p.getUniqueId().equals(initiator.requirePlayer())) {
            throw new IllegalArgumentException("Menu initiator player mismatch");
        }
        execution.check(initiator);
        closeView(p, true, initiator.invocationId());
    }

    /**
     * Close owned views during host shutdown without scheduling actions after admission is sealed.
     */
    public void closeForShutdown(Player p) {
        closeView(p, false, null);
    }

    private final Set<UUID> suppressClose = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<UUID, UUID> closeInitiators = new java.util.concurrent.ConcurrentHashMap<>();

    private void closeView(Player p, boolean actions, UUID except) {
        UUID id = p.getUniqueId();
        execution.requirePlayerLane(p);
        var owned = sessions.current(id).orElse(null);
        if (owned == null) {
            return;
        }
        if (!actions) {
            suppressClose.add(id);
        }
        UUID previous = except == null ? null : closeInitiators.put(id, except);
        try {
            if (owned.visible(p.getOpenInventory().getTopInventory())) {
                p.closeInventory();
            }
            if (!owned.visible(p.getOpenInventory().getTopInventory())) {
                sessions.nativeClosed(id, owned)
                    .ifPresent(
                        s -> {
                            s.retire(except);
                            if (actions) {
                                closeHook(p, s);
                            }
                        }
                    );
            }
        } finally {
            if (except != null) {
                if (previous == null) {
                    closeInitiators.remove(id, except);
                } else {
                    closeInitiators.replace(id, except, previous);
                }
            }
            if (!actions) {
                suppressClose.remove(id);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void click(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) {
            return;
        }
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder holder)) {
            return;
        }
        var owned = sessions.current(p.getUniqueId())
            .filter(s -> s.visible(top) && holder.owner.equals(p.getUniqueId()))
            .orElse(null);
        boolean prior = e.isCancelled();
        int slot = e.getRawSlot();
        boolean inTop = slot >= 0 && slot < top.getSize();
        if (!inTop) {
            // Bottom permissive policy is restricted to operations which cannot move into top.
            int hotbar = e.getHotbarButton();
            boolean marked = items.identity(e.getCurrentItem()).isPresent()
                || items.identity(e.getCursor()).isPresent()
                || hotbar >= 0
                    && items.identity(p.getInventory().getItem(hotbar)).isPresent()
                || e.getClick() == ClickType.SWAP_OFFHAND
                    && items.identity(p.getInventory().getItemInOffHand())
                        .isPresent();
            if (owned == null
                || !owned.definition.policy().allowPlayerInventoryClicks()
                || slot < 0
                || marked
                || e.isShiftClick()
                || e.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY
                || e.getAction() == InventoryAction.COLLECT_TO_CURSOR
                || e.getAction() == InventoryAction.UNKNOWN) {
                e.setCancelled(true);
            }
            return;
        }
        e.setCancelled(true);
        if (prior || owned == null) {
            return;
        }
        var button = owned.definition.buttons().get(slot);
        if (button == null
            || items.identity(e.getCurrentItem())
                .filter(
                    i -> i.session().equals(holder.generation)
                        && i.item().equals(button.item().id())
                )
                .isEmpty()) {
            return;
        }
        UUID viewer = p.getUniqueId();
        var ctx = capture.apply(p);
        execution.check(ctx);
        // A replaced catalogue's stale displayed actions never bypass new authorization.
        var registered = menus.get(owned.definition.id());
        if (registered == null) {
            return;
        }
        if (!registered.openCondition().test(ctx)) {
            dispatch(viewer, registered.id(), Phase.OPEN_DENIED, registered.onDenied(), ctx);
            return;
        }
        if (registered != owned.definition) {
            return;
        } // refresh/reopen must publish the registered button generation.
        if (!button.visible().test(ctx)) {
            return;
        }
        button.interaction(
            me.blueslime.meteor.minecraft.ui.api.MenuClick.fromNativeName(
                e.getClick().name()
            )
        )
            .ifPresent(
                rule -> {
                    boolean allowed = rule.condition().test(ctx);
                    dispatch(
                        viewer,
                        owned.definition.id(),
                        allowed ? Phase.INTERACTION : Phase.INTERACTION_DENIED,
                        allowed ? rule.allowed() : rule.denied(),
                        ctx,
                        owned
                    );
                }
            );
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void drag(InventoryDragEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder holder)) {
            return;
        }
        var owned = sessions.current(e.getWhoClicked().getUniqueId())
            .filter(
                s -> s.visible(top)
                    && holder.owner.equals(
                        e.getWhoClicked().getUniqueId()
                    )
            )
            .orElse(null);
        if (owned == null
            || !owned.definition.policy().allowPlayerInventoryDrag()
            || e.getRawSlots().stream().anyMatch(i -> i < top.getSize())
            || items.identity(e.getOldCursor()).isPresent()
            || e.getNewItems().values().stream().anyMatch(i -> items.identity(i).isPresent())) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void closed(InventoryCloseEvent e) {
        if (!(e.getPlayer() instanceof Player p)) {
            return;
        }
        UUID id = p.getUniqueId();
        sessions.current(id)
            .filter(s -> s.visible(e.getInventory()))
            .flatMap(s -> sessions.nativeClosed(id, s))
            .ifPresent(
                s -> {
                    s.retire(closeInitiators.get(id));
                    if (!suppressClose.contains(id)) {
                        closeHook(p, s);
                    }
                }
            );
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        sessions.retire(e.getPlayer().getUniqueId()).ifPresent(Open::retire);
    }

    private void closeHook(Player player, Open open) {
        var id = player.getUniqueId();
        try {
            if (!open.definition.onClose().steps().isEmpty()) {
                dispatch(
                    id,
                    open.definition.id(),
                    Phase.CLOSE,
                    open.definition.onClose(),
                    capture.apply(player)
                );
            }
        } catch (RuntimeException failure) {
            outcomes.accept(
                new Dispatch(
                    id,
                    open.definition.id(),
                    Phase.CLOSE,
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

    private void dispatch(
        UUID player,
        NamespacedKey menu,
        Phase phase,
        ActionPlan plan,
        ActionContext context
    ) {
        dispatch(player, menu, phase, plan, context, null);
    }

    private void dispatch(
        UUID player,
        NamespacedKey menu,
        Phase phase,
        ActionPlan plan,
        ActionContext context,
        Open owner
    ) {
        if (plan.steps().isEmpty()) {
            return;
        }
        try {
            var handle = engine.execute(plan, context);
            if (owner != null) {
                owner.track(context.invocationId(), handle);
            }
            handle.result()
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
                        outcomes.accept(new Dispatch(player, menu, phase, outcome));
                    }
                );
        } catch (RuntimeException failure) {
            outcomes.accept(
                new Dispatch(
                    player,
                    menu,
                    phase,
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

    @Override
    public void close() {
        admission.seal();
        if (!sessions.isEmpty()) {
            throw new IllegalStateException("Close open menus on owning lanes first");
        }
        HandlerList.unregisterAll(this);
        menus = Map.of();
    }
}
