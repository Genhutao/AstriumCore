package org.bukkit.event.entity;

public class EntityTransformEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.util.List<org.bukkit.entity.Entity> convertedList = null;
    private final org.bukkit.entity.Entity converted = null;
    private final org.bukkit.event.entity.EntityTransformEvent.TransformReason transformReason = null;
    private boolean cancelled = false;
    public EntityTransformEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.entity.Entity> getTransformedEntities() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getTransformedEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.EntityTransformEvent.TransformReason getTransformReason() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum TransformReason {
        CURED, FROZEN, INFECTION, DROWNED, SHEARED, LIGHTNING, SPLIT, PIGLIN_ZOMBIFIED, METAMORPHOSIS, UNKNOWN;
    }
}
