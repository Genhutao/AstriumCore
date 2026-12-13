package org.bukkit.event.server;

public class ServerLoadEvent extends org.bukkit.event.server.ServerEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.server.ServerLoadEvent.LoadType type = null;
    public ServerLoadEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.server.ServerLoadEvent.LoadType getType() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum LoadType {
        STARTUP, RELOAD;
    }
}
