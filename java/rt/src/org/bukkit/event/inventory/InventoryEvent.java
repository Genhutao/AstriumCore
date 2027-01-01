package org.bukkit.event.inventory;

import java.util.List;
import java.util.Objects;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;

public class InventoryEvent extends Event {
    protected InventoryView transaction;

    public InventoryEvent(InventoryView view) {
        transaction = Objects.requireNonNull(view, "view");
    }

    public InventoryView getView() { return transaction; }
    public Inventory getInventory() { return transaction.getTopInventory(); }
    public List<HumanEntity> getViewers() { return getInventory().getViewers(); }

    private static final HandlerList HANDLERS = new HandlerList();
    public static HandlerList getHandlerList() { return HANDLERS; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
}
