package io.papermc.paper.event.player;

public class PlayerItemGroupCooldownEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.NamespacedKey cooldownGroup = null;
    private int cooldown = 0;
    private boolean cancelled = false;
    public PlayerItemGroupCooldownEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.NamespacedKey getCooldownGroup() { throw new UnsupportedOperationException("stub"); }
    public int getCooldown() { throw new UnsupportedOperationException("stub"); }
    public void setCooldown(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
