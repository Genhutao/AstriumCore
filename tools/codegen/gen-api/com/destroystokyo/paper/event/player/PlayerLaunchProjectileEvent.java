package com.destroystokyo.paper.event.player;

public class PlayerLaunchProjectileEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Projectile projectile = null;
    private final org.bukkit.inventory.ItemStack itemStack = null;
    private boolean consumeItem = false;
    private boolean cancelled = false;
    public PlayerLaunchProjectileEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Projectile getProjectile() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItemStack() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldConsume() { throw new UnsupportedOperationException("stub"); }
    public void setShouldConsume(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
