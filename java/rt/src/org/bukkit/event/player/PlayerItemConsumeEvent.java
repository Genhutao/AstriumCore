package org.bukkit.event.player;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Fired at the end of use, before the item, its effects or its container are committed. */
public class PlayerItemConsumeEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final EquipmentSlot hand;
    private ItemStack item;
    private ItemStack replacement;
    private boolean cancelled;

    public PlayerItemConsumeEvent(Player player, ItemStack item, EquipmentSlot hand) {
        super(player);
        this.item = item;
        this.hand = hand;
    }

    public PlayerItemConsumeEvent(Player player, ItemStack item) {
        this(player, item, EquipmentSlot.HAND);
    }

    public ItemStack getItem() { return item.clone(); }
    public void setItem(ItemStack item) { this.item = item == null ? new ItemStack(Material.AIR) : item; }
    public EquipmentSlot getHand() { return hand; }
    public ItemStack getReplacement() { return replacement; }
    public void setReplacement(ItemStack replacement) { this.replacement = replacement; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
