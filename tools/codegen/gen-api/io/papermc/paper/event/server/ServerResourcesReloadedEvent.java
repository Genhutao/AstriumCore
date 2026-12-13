package io.papermc.paper.event.server;

public class ServerResourcesReloadedEvent extends org.bukkit.event.server.ServerEvent {
    public static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final io.papermc.paper.event.server.ServerResourcesReloadedEvent.Cause cause = null;
    public ServerResourcesReloadedEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.event.server.ServerResourcesReloadedEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        COMMAND, PLUGIN;
    }
}
