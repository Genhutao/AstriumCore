package com.destroystokyo.paper.event.entity;

public class PreCreatureSpawnEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.Location location = null;
    private final org.bukkit.entity.EntityType type = null;
    private final org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason reason = null;
    private boolean shouldAbortSpawn = false;
    private boolean cancelled = false;
    public PreCreatureSpawnEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getSpawnLocation() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.EntityType getType() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason getReason() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldAbortSpawn() { throw new UnsupportedOperationException("stub"); }
    public void setShouldAbortSpawn(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
