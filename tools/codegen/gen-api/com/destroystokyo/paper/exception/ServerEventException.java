package com.destroystokyo.paper.exception;

public class ServerEventException extends com.destroystokyo.paper.exception.ServerPluginException {
    private final org.bukkit.event.Listener listener = null;
    private final org.bukkit.event.Event event = null;
    public ServerEventException() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.Listener getListener() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.Event getEvent() { throw new UnsupportedOperationException("stub"); }
}
