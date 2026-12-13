package io.papermc.paper.event.player;

public class PlayerServerFullCheckEvent extends org.bukkit.event.Event {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final com.destroystokyo.paper.profile.PlayerProfile profile = null;
    private net.kyori.adventure.text.Component kickMessage = null;
    private boolean allow = false;
    public PlayerServerFullCheckEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component kickMessage() { throw new UnsupportedOperationException("stub"); }
    public void deny(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public com.destroystokyo.paper.profile.PlayerProfile getPlayerProfile() { throw new UnsupportedOperationException("stub"); }
    public void allow(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isAllowed() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
