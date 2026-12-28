package me.blueslime.meteor.bukkit.ui;

import org.bukkit.inventory.InventoryHolder;

/**
 * Marker for a top inventory whose owner handles all native top-slot clicks. Shared inventory
 * guards must not pre-cancel a normal managed top click before that owner's dispatcher. Harmful
 * cursor/hotbar swaps stay denied.
 */
public interface ProtectedTopInventory extends InventoryHolder {}
