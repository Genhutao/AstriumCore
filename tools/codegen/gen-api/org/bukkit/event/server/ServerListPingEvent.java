package org.bukkit.event.server;

public class ServerListPingEvent extends org.bukkit.event.server.ServerEvent implements java.lang.Iterable<org.bukkit.entity.Player> {
    private static final int MAGIC_PLAYER_COUNT = -2147483648;
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.lang.String hostname = null;
    private final java.net.InetAddress address = null;
    private final int numPlayers = 0;
    private net.kyori.adventure.text.Component motd = null;
    private int maxPlayers = 0;
    public ServerListPingEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getHostname() { throw new UnsupportedOperationException("stub"); }
    public java.net.InetAddress getAddress() { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component motd() { throw new UnsupportedOperationException("stub"); }
    public void motd(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getMotd() { throw new UnsupportedOperationException("stub"); }
    public void setMotd(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public int getNumPlayers() { throw new UnsupportedOperationException("stub"); }
    public int getMaxPlayers() { throw new UnsupportedOperationException("stub"); }
    public void setMaxPlayers(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean shouldSendChatPreviews() { throw new UnsupportedOperationException("stub"); }
    public void setServerIcon(org.bukkit.util.CachedServerIcon p0) throws java.lang.IllegalArgumentException, java.lang.UnsupportedOperationException { throw new UnsupportedOperationException("stub"); }
    public java.util.Iterator<org.bukkit.entity.Player> iterator() throws java.lang.UnsupportedOperationException { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
