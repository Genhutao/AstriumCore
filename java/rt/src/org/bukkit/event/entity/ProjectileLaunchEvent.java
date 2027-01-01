package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;

public class ProjectileLaunchEvent extends EntitySpawnEvent implements Cancellable {
    public ProjectileLaunchEvent(Entity entity) { super(entity); }
    @Override public Projectile getEntity() { return (Projectile) entity; }
    @Override public boolean isCancelled() { return super.isCancelled(); }
    @Override public void setCancelled(boolean value) { super.setCancelled(value); }
    // The runtime checks for a concrete dispatch source at registration.
    // Keep the shared parent list used by real Paper plugins.
    public static org.bukkit.event.HandlerList getHandlerList() { return EntitySpawnEvent.getHandlerList(); }
}
