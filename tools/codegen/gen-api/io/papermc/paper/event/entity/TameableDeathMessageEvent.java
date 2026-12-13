package io.papermc.paper.event.entity;

public class TameableDeathMessageEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private net.kyori.adventure.text.Component deathMessage = null;
    private boolean cancelled = false;
    public TameableDeathMessageEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public void deathMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component deathMessage() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Tameable getEntity() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
