package org.bukkit.event.server;

public class ServerCommandEvent extends org.bukkit.event.server.ServerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.command.CommandSender sender = null;
    private java.lang.String command = null;
    private boolean cancelled = false;
    public ServerCommandEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.command.CommandSender getSender() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getCommand() { throw new UnsupportedOperationException("stub"); }
    public void setCommand(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
