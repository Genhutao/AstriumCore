package io.papermc.paper.event.player;

public class PlayerChangeBeaconEffectEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.Block beacon = null;
    private org.bukkit.potion.PotionEffectType primary = null;
    private org.bukkit.potion.PotionEffectType secondary = null;
    private boolean consumeItem = false;
    private boolean cancelled = false;
    public PlayerChangeBeaconEffectEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.potion.PotionEffectType getPrimary() { throw new UnsupportedOperationException("stub"); }
    public void setPrimary(org.bukkit.potion.PotionEffectType p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.potion.PotionEffectType getSecondary() { throw new UnsupportedOperationException("stub"); }
    public void setSecondary(org.bukkit.potion.PotionEffectType p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getBeacon() { throw new UnsupportedOperationException("stub"); }
    public boolean willConsumeItem() { throw new UnsupportedOperationException("stub"); }
    public void setConsumeItem(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
