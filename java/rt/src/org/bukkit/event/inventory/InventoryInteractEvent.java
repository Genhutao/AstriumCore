package org.bukkit.event.inventory;

import org.bukkit.entity.HumanEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.inventory.InventoryView;

public abstract class InventoryInteractEvent extends InventoryEvent implements Cancellable {
    private Result result = Result.DEFAULT;

    public InventoryInteractEvent(InventoryView view) { super(view); }

    public HumanEntity getWhoClicked() { return getView().getPlayer(); }
    public Result getResult() { return result; }
    public void setResult(Result value) { result = value; }
    @Override public boolean isCancelled() { return result == Result.DENY; }
    @Override public void setCancelled(boolean cancel) { result = cancel ? Result.DENY : Result.ALLOW; }
}
