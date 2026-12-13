package io.papermc.paper.event.entity;

public class EntityMoveEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private org.bukkit.Location from = null;
    private org.bukkit.Location to = null;
    private boolean cancelled = false;
    public EntityMoveEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getFrom() { throw new UnsupportedOperationException("stub"); }
    public void setFrom(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getTo() { throw new UnsupportedOperationException("stub"); }
    public void setTo(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    public boolean hasChangedPosition() { throw new UnsupportedOperationException("stub"); }
    public boolean hasExplicitlyChangedPosition() { throw new UnsupportedOperationException("stub"); }
    public boolean hasChangedBlock() { throw new UnsupportedOperationException("stub"); }
    public boolean hasExplicitlyChangedBlock() { throw new UnsupportedOperationException("stub"); }
    public boolean hasChangedOrientation() { throw new UnsupportedOperationException("stub"); }
    private void validateLocation(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
