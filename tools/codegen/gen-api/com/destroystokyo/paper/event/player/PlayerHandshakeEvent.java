package com.destroystokyo.paper.event.player;

public class PlayerHandshakeEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.lang.String originalHandshake = null;
    private final java.lang.String originalSocketAddressHostname = null;
    private java.lang.String serverHostname = null;
    private java.lang.String socketAddressHostname = null;
    private java.util.UUID uniqueId = null;
    private java.lang.String propertiesJson = null;
    private boolean failed = false;
    private net.kyori.adventure.text.Component failMessage = null;
    private boolean cancelled = false;
    public PlayerHandshakeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getOriginalHandshake() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getOriginalSocketAddressHostname() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getServerHostname() { throw new UnsupportedOperationException("stub"); }
    public void setServerHostname(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getSocketAddressHostname() { throw new UnsupportedOperationException("stub"); }
    public void setSocketAddressHostname(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.UUID getUniqueId() { throw new UnsupportedOperationException("stub"); }
    public void setUniqueId(java.util.UUID p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getPropertiesJson() { throw new UnsupportedOperationException("stub"); }
    public boolean isFailed() { throw new UnsupportedOperationException("stub"); }
    public void setFailed(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public void setPropertiesJson(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component failMessage() { throw new UnsupportedOperationException("stub"); }
    public void failMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getFailMessage() { throw new UnsupportedOperationException("stub"); }
    public void setFailMessage(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
