package org.bukkit.event.inventory;

import org.bukkit.entity.HumanEntity;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.InventoryView;

public class InventoryCloseEvent extends InventoryEvent {
    public enum Reason { UNKNOWN, TELEPORT, CANT_USE, UNLOADED, OPEN_NEW, PLAYER, DISCONNECT, DEATH, PLUGIN }
    private final Reason reason;

    public InventoryCloseEvent(InventoryView view) { this(view, Reason.UNKNOWN); }

    public InventoryCloseEvent(InventoryView view, Reason reason) {
        super(view);
        this.reason = reason;
    }

    public final HumanEntity getPlayer() { return getView().getPlayer(); }
    public Reason getReason() { return reason; }

    private static final HandlerList HANDLERS = new HandlerList();
    public static HandlerList getHandlerList() { return HANDLERS; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
}
