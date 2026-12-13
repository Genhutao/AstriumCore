package io.papermc.paper.event.connection;

public class PlayerConnectionValidateLoginEvent extends org.bukkit.event.Event {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final io.papermc.paper.connection.PlayerConnection connection = null;
    private net.kyori.adventure.text.Component kickMessage = null;
    public PlayerConnectionValidateLoginEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.connection.PlayerConnection getConnection() { throw new UnsupportedOperationException("stub"); }
    public void allow() { throw new UnsupportedOperationException("stub"); }
    public void kickMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component getKickMessage() { throw new UnsupportedOperationException("stub"); }
    public boolean isAllowed() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
