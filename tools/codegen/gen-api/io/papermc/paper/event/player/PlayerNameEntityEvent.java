package io.papermc.paper.event.player;

public class PlayerNameEntityEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private org.bukkit.entity.LivingEntity entity = null;
    private net.kyori.adventure.text.Component name = null;
    private boolean persistent = false;
    private boolean cancelled = false;
    public PlayerNameEntityEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component getName() { throw new UnsupportedOperationException("stub"); }
    public void setName(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getEntity() { throw new UnsupportedOperationException("stub"); }
    public void setEntity(org.bukkit.entity.LivingEntity p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isPersistent() { throw new UnsupportedOperationException("stub"); }
    public void setPersistent(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
