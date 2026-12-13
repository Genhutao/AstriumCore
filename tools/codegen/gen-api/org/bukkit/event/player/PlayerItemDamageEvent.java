package org.bukkit.event.player;

public class PlayerItemDamageEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.ItemStack item = null;
    private final int originalDamage = 0;
    private int damage = 0;
    private boolean cancelled = false;
    public PlayerItemDamageEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItem() { throw new UnsupportedOperationException("stub"); }
    public int getDamage() { throw new UnsupportedOperationException("stub"); }
    public void setDamage(int p0) { throw new UnsupportedOperationException("stub"); }
    public int getOriginalDamage() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
