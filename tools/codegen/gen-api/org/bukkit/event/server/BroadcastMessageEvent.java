package org.bukkit.event.server;

public class BroadcastMessageEvent extends org.bukkit.event.server.ServerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.util.Set<org.bukkit.command.CommandSender> recipients = null;
    private net.kyori.adventure.text.Component message = null;
    private boolean cancelled = false;
    public BroadcastMessageEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component message() { throw new UnsupportedOperationException("stub"); }
    public void message(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getMessage() { throw new UnsupportedOperationException("stub"); }
    public void setMessage(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<org.bukkit.command.CommandSender> getRecipients() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
