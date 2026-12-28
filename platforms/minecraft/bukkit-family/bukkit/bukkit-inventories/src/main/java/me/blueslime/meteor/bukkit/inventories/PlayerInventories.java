package me.blueslime.meteor.bukkit.inventories;

import me.blueslime.meteor.minecraft.items.api.ItemDefinition;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.bukkit.items.*;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.bukkit.ui.SessionRegistry;
import me.blueslime.meteor.bukkit.ui.ProtectedTopInventory;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import java.util.*;

/**
 * Managed inventory overlays only vacant or already-managed slots. Foreign stacks never move to an
 * ephemeral escrow. Strict replacement refuses a foreign occupied destination rather than risk
 * losing a player's items.
 */
public final class PlayerInventories implements Listener, AutoCloseable {
    public enum ReplacementPolicy {
        SKIP,
        REJECT,
        RELOCATE
    }

    private record Layout(
        Map<Integer, ItemDefinition> slots,
        List<InventoryRelocation.Move<ItemStack>> moved
    ) {}

    public record ApplyResult(
        UUID generation,
        Set<Integer> installed,
        Set<Integer> skipped,
        Map<Integer, Integer> relocated
    ) {
        public ApplyResult {
            installed = Set.copyOf(installed);
            skipped = Set.copyOf(skipped);
            relocated = Map.copyOf(relocated);
        }

        public ApplyResult(UUID generation, Set<Integer> installed, Set<Integer> skipped) {
            this(generation, installed, skipped, Map.of());
        }
    }

    private final me.blueslime.meteor.bukkit.ui.GameplayAdmission admission = new me.blueslime.meteor.bukkit.ui.GameplayAdmission();
    private final SessionRegistry<Layout> sessions = new SessionRegistry<>();
    private final BukkitItems items;
    private final BukkitExecution execution;

    public PlayerInventories(BukkitItems items, BukkitExecution execution) {
        this.items = Objects.requireNonNull(items);
        this.execution = Objects.requireNonNull(execution);
    }

    private boolean managed(ItemStack stack) {
        return items.identity(stack).isPresent();
    }

    private static ItemStack snapshot(ItemStack stack) {
        return stack == null || stack.getType().isAir() ? null : stack.clone();
    }

    private ManagedLayout.Slots<ItemStack> slots(Player player) {
        var inventory = player.getInventory();
        return new ManagedLayout.Slots<>() {
            public ItemStack read(int slot) {
                return snapshot(inventory.getItem(slot));
            }

            public void write(int slot, ItemStack stack) {
                inventory.setItem(slot, snapshot(stack));
            }
        };
    }

    private Map<Integer, ItemStack> snapshot(ManagedLayout.Slots<ItemStack> slots) {
        var current = new HashMap<Integer, ItemStack>(41);
        for (int i = 0; i <= 40; i++) {
            current.put(i, slots.read(i));
        }
        return current;
    }

    public void apply(
        Player player,
        ActionContext context,
        Map<Integer, ItemDefinition> layout,
        boolean replaceOccupied
    ) {
        applyLayout(player, context, layout, replaceOccupied);
    }

    /**
     * False: skip foreign occupied destinations. True: all requested destinations must be
     * available. No original is removed. Render and preflight before writes.
     */
    public java.util.concurrent.CompletionStage<Void> seal() {
        return admission.seal();
    }

    public Set<UUID> activePlayers() {
        return sessions.snapshot().keySet();
    }

    public ApplyResult applyLayout(
        Player player,
        ActionContext context,
        Map<Integer, ItemDefinition> layout,
        boolean replaceOccupied
    ) {
        return applyLayout(
            player,
            context,
            layout,
            replaceOccupied ? ReplacementPolicy.REJECT : ReplacementPolicy.SKIP
        );
    }

    public ApplyResult applyLayout(
        Player player,
        ActionContext context,
        Map<Integer, ItemDefinition> layout,
        ReplacementPolicy policy
    ) {
        try (var lease = admission.enter()) {
            return applyLayoutOwned(player, context, layout, Objects.requireNonNull(policy));
        }
    }

    private ApplyResult applyLayoutOwned(
        Player player,
        ActionContext context,
        Map<Integer, ItemDefinition> layout,
        ReplacementPolicy policy
    ) {
        UUID playerId = player.getUniqueId();
        if (!playerId.equals(context.requirePlayer())) {
            throw new IllegalArgumentException("Context player mismatch");
        }
        execution.requirePlayerLane(player);
        execution.check(context);
        layout = Map.copyOf(layout);
        if (layout.size() > 41 || layout.keySet().stream().anyMatch(i -> i < 0 || i > 40)) {
            throw new IllegalArgumentException("Invalid player slot");
        }
        var generation = UUID.randomUUID();
        var rendered = new HashMap<Integer, ItemStack>();
        for (var entry : layout.entrySet()) {
            rendered.put(entry.getKey(), items.render(entry.getValue(), context, generation));
        }
        var slots = slots(player);
        var previous = sessions.current(playerId).map(s -> s.value().moved()).orElse(List.of());
        var plan = InventoryRelocation.plan(
            snapshot(slots),
            rendered,
            previous,
            Objects::isNull,
            this::managed,
            policy
        );
        execution.check(context);
        InventoryRelocation.commit(plan, slots);
        var owned = new HashMap<Integer, ItemDefinition>();
        for (int slot : plan.installed()) {
            owned.put(slot, layout.get(slot));
        }
        if (owned.isEmpty() && plan.relocated().isEmpty()) {
            sessions.current(playerId).ifPresent(s -> sessions.remove(playerId, s));
        } else {
            sessions.replace(
                playerId,
                new SessionRegistry.Session<>(
                    generation,
                    new Layout(Map.copyOf(owned), plan.relocated())
                )
            );
        }
        var relocations = new HashMap<Integer, Integer>();
        plan.relocated().forEach(m -> relocations.put(m.original(), m.storage()));
        return new ApplyResult(generation, plan.installed(), plan.skipped(), relocations);
    }

    /** Marked stale or misplaced stacks never grant custom actions. */
    public boolean ownsAt(Player player, BukkitItems.Identity identity, EquipmentSlot hand) {
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) {
            return false;
        }
        int slot = hand == EquipmentSlot.HAND ? player.getInventory().getHeldItemSlot() : 40;
        return sessions.current(player.getUniqueId())
            .filter(s -> s.generation().equals(identity.session()))
            .map(s -> s.value().slots().get(slot))
            .filter(d -> d.id().equals(identity.item()))
            .filter(
                d -> items.identity(player.getInventory().getItem(slot))
                    .filter(identity::equals)
                    .isPresent()
            )
            .isPresent();
    }

    public boolean owns(Player player, BukkitItems.Identity identity) {
        return ownsAt(player, identity, EquipmentSlot.HAND)
            || ownsAt(player, identity, EquipmentSlot.OFF_HAND);
    }

    /** Remove only stacks marked by this service, even when displaced/stale. Never touch originals. */
    public void clear(Player player) {
        UUID id = player.getUniqueId();
        execution.requirePlayerLane(player);
        var slots = slots(player);
        var previous = sessions.current(id).map(s -> s.value().moved()).orElse(List.of());
        InventoryRelocation.commit(
            InventoryRelocation.plan(
                snapshot(slots),
                Map.of(),
                previous,
                Objects::isNull,
                this::managed,
                ReplacementPolicy.SKIP
            ),
            slots
        );
        if (managed(player.getItemOnCursor())) {
            player.setItemOnCursor(null);
        }
        sessions.current(id).ifPresent(s -> sessions.remove(id, s));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void join(PlayerJoinEvent event) {
        clear(event.getPlayer());
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        clear(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void respawn(PlayerRespawnEvent event) {
        clear(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void death(PlayerDeathEvent e) {
        e.getDrops().removeIf(this::managed);
        if (e.getKeepInventory()) {
            clear(e.getEntity());
        } else {
            sessions.current(e.getEntity().getUniqueId())
                .ifPresent(s -> sessions.remove(e.getEntity().getUniqueId(), s));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void drop(PlayerDropItemEvent e) {
        if (managed(e.getItemDrop().getItemStack())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void swap(PlayerSwapHandItemsEvent e) {
        if (managed(e.getMainHandItem()) || managed(e.getOffHandItem())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void click(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) {
            return;
        }
        int hotbar = e.getHotbarButton();
        boolean cursorOrSwap = managed(e.getCursor())
            || hotbar >= 0 && managed(p.getInventory().getItem(hotbar))
            || e.getClick() == ClickType.SWAP_OFFHAND
                && managed(p.getInventory().getItemInOffHand());
        if (cursorOrSwap) {
            e.setCancelled(true);
            return;
        }
        var top = e.getView().getTopInventory();
        boolean delegatedTop = top.getHolder() instanceof ProtectedTopInventory
            && e.getRawSlot() >= 0
            && e.getRawSlot() < top.getSize();
        if (!delegatedTop && managed(e.getCurrentItem())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void drag(InventoryDragEvent e) {
        if (managed(e.getOldCursor())
            || e.getNewItems().values().stream().anyMatch(this::managed)) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void consume(PlayerItemConsumeEvent e) {
        if (managed(e.getItem())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void damage(PlayerItemDamageEvent e) {
        if (managed(e.getItem())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void place(BlockPlaceEvent e) {
        if (managed(e.getItemInHand())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void bucketFill(PlayerBucketFillEvent e) {
        if (managed(hand(e.getPlayer(), e.getHand()))) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void bucketEmpty(PlayerBucketEmptyEvent e) {
        if (managed(hand(e.getPlayer(), e.getHand()))) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void armorStand(PlayerArmorStandManipulateEvent e) {
        if (managed(e.getPlayerItem()) || managed(e.getArmorStandItem())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void combat(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player p
            && execution.ownsPlayerLane(p)
            && managed(p.getInventory().getItemInMainHand())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void shoot(EntityShootBowEvent e) {
        if (managed(e.getBow()) || managed(e.getConsumable())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void pickup(EntityPickupItemEvent e) {
        if (managed(e.getItem().getItemStack())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void hopperPickup(InventoryPickupItemEvent e) {
        if (managed(e.getItem().getItemStack())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void hopperMove(InventoryMoveItemEvent e) {
        if (managed(e.getItem())) {
            e.setCancelled(true);
        }
    }

    private static ItemStack hand(Player p, EquipmentSlot slot) {
        return slot == EquipmentSlot.OFF_HAND
            ? p.getInventory().getItemInOffHand()
            : p.getInventory().getItemInMainHand();
    }

    /** Call clear on the native lanes before unregistering. */
    @Override
    public void close() {
        admission.seal();
        if (!sessions.snapshot().isEmpty()) {
            throw new IllegalStateException(
                "Clear active managed layouts on their native lanes first"
            );
        }
        HandlerList.unregisterAll(this);
    }
}
