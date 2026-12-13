package com.destroystokyo.paper.event.player;

public class PlayerAttackEntityCooldownResetEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Entity attackedEntity = null;
    private final float cooledAttackStrength = 0f;
    private boolean cancelled = false;
    public PlayerAttackEntityCooldownResetEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public float getCooledAttackStrength() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getAttackedEntity() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
