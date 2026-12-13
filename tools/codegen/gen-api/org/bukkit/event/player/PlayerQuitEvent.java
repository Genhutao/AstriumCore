package org.bukkit.event.player;

public class PlayerQuitEvent extends org.bukkit.event.player.PlayerEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.player.PlayerQuitEvent.QuitReason reason = null;
    private net.kyori.adventure.text.Component quitMessage = null;
    public PlayerQuitEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component quitMessage() { throw new UnsupportedOperationException("stub"); }
    public void quitMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getQuitMessage() { throw new UnsupportedOperationException("stub"); }
    public void setQuitMessage(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerQuitEvent.QuitReason getReason() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum QuitReason {
        DISCONNECTED, KICKED, TIMED_OUT, ERRONEOUS_STATE;
    }
}
