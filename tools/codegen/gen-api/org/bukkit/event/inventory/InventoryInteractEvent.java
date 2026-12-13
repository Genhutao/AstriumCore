package org.bukkit.event.inventory;

public abstract class InventoryInteractEvent extends org.bukkit.event.inventory.InventoryEvent implements org.bukkit.event.Cancellable {
    private org.bukkit.event.Event.Result result = null;
    public InventoryInteractEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.HumanEntity getWhoClicked() { throw new UnsupportedOperationException("stub"); }
    public void setResult(org.bukkit.event.Event.Result p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.Event.Result getResult() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
}
