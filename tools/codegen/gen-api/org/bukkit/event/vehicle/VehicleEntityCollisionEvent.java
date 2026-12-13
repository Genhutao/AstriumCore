package org.bukkit.event.vehicle;

public class VehicleEntityCollisionEvent extends org.bukkit.event.vehicle.VehicleCollisionEvent implements org.bukkit.event.Cancellable {
    private final org.bukkit.entity.Entity entity = null;
    private boolean cancelledPickup = false;
    private boolean cancelledCollision = false;
    private boolean cancelled = false;
    public VehicleEntityCollisionEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getEntity() { throw new UnsupportedOperationException("stub"); }
    public boolean isPickupCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setPickupCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCollisionCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCollisionCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
}
