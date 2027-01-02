package com.destroystokyo.paper.event.player;

import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

public class PlayerElytraBoostEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ItemStack stack;
    private final Firework rocket;
    private final EquipmentSlot hand;
    private boolean consume = true;
    private boolean cancelled;

    public PlayerElytraBoostEvent(Player player, ItemStack stack, Firework rocket, EquipmentSlot hand) {
        super(player);
        this.stack = stack;
        this.rocket = rocket;
        this.hand = hand;
    }
    public ItemStack getItemStack() { return stack; }
    public Firework getFirework() { return rocket; }
    public EquipmentSlot getHand() { return hand; }
    public boolean shouldConsume() { return consume; }
    public void setShouldConsume(boolean consume) { this.consume = consume; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
