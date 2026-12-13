package org.bukkit.event.server;

public class TabCompleteEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.command.CommandSender sender = null;
    private final java.lang.String buffer = null;
    private final boolean isCommand = false;
    private final org.bukkit.Location location = null;
    private java.util.List<java.lang.String> completions = null;
    private boolean cancelled = false;
    public TabCompleteEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.command.CommandSender getSender() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getBuffer() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<java.lang.String> getCompletions() { throw new UnsupportedOperationException("stub"); }
    public void setCompletions(java.util.List<java.lang.String> p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCommand() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getLocation() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
