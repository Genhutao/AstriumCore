package org.bukkit.event.player;

public class PlayerPreLoginEvent extends org.bukkit.event.Event {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.lang.String name = null;
    private final java.net.InetAddress ipAddress = null;
    private final java.util.UUID uniqueId = null;
    private org.bukkit.event.player.PlayerPreLoginEvent.Result result = null;
    private net.kyori.adventure.text.Component message = null;
    public PlayerPreLoginEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerPreLoginEvent.Result getResult() { throw new UnsupportedOperationException("stub"); }
    public void setResult(org.bukkit.event.player.PlayerPreLoginEvent.Result p0) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component kickMessage() { throw new UnsupportedOperationException("stub"); }
    public void kickMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public void disallow(org.bukkit.event.player.PlayerPreLoginEvent.Result p0, net.kyori.adventure.text.Component p1) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getKickMessage() { throw new UnsupportedOperationException("stub"); }
    public void setKickMessage(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public void allow() { throw new UnsupportedOperationException("stub"); }
    public void disallow(org.bukkit.event.player.PlayerPreLoginEvent.Result p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getName() { throw new UnsupportedOperationException("stub"); }
    public java.net.InetAddress getAddress() { throw new UnsupportedOperationException("stub"); }
    public java.util.UUID getUniqueId() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Result {
        ALLOWED, KICK_FULL, KICK_BANNED, KICK_WHITELIST, KICK_OTHER;
    }
}
