package io.papermc.paper.event.entity;

public class EntityCompostItemEvent extends io.papermc.paper.event.block.CompostItemEvent implements org.bukkit.event.Cancellable {
    private final org.bukkit.entity.Entity entity = null;
    private boolean cancelled = false;
    public EntityCompostItemEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getEntity() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
}
