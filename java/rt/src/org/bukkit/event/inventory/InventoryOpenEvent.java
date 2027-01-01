package org.bukkit.event.inventory;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.InventoryView;

public class InventoryOpenEvent extends InventoryEvent implements Cancellable {
    private Component title;

    public InventoryOpenEvent(InventoryView view) { super(view); }
    public final HumanEntity getPlayer() { return getView().getPlayer(); }
    public Component titleOverride() { return title; }
    public void titleOverride(Component title) { this.title = title; }

    private static final HandlerList HANDLERS = new HandlerList();
    public static HandlerList getHandlerList() { return HANDLERS; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
}
