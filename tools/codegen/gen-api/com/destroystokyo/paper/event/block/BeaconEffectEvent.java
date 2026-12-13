package com.destroystokyo.paper.event.block;

public class BeaconEffectEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Player player = null;
    private final boolean primary = false;
    private org.bukkit.potion.PotionEffect effect = null;
    private boolean cancelled = false;
    public BeaconEffectEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.potion.PotionEffect getEffect() { throw new UnsupportedOperationException("stub"); }
    public void setEffect(org.bukkit.potion.PotionEffect p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public boolean isPrimary() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
