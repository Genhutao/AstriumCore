package org.bukkit.event.player;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.EquipmentSlot;

public class PlayerInteractEntityEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    protected Entity clickedEntity;
    private final EquipmentSlot hand;
    private boolean cancelled;

    public PlayerInteractEntityEvent(Player player, Entity clicked) {
        this(player, clicked, EquipmentSlot.HAND);
    }

    public PlayerInteractEntityEvent(Player player, Entity clicked, EquipmentSlot hand) {
        super(player);
        this.clickedEntity = clicked;
        this.hand = hand;
    }

    public Entity getRightClicked() { return clickedEntity; }
    public EquipmentSlot getHand() { return hand; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
