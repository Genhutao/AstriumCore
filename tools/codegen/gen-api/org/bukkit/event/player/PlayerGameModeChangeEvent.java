package org.bukkit.event.player;

public class PlayerGameModeChangeEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.GameMode newGameMode = null;
    private final org.bukkit.event.player.PlayerGameModeChangeEvent.Cause cause = null;
    private net.kyori.adventure.text.Component cancelMessage = null;
    private boolean cancelled = false;
    public PlayerGameModeChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.GameMode getNewGameMode() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerGameModeChangeEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component cancelMessage() { throw new UnsupportedOperationException("stub"); }
    public void cancelMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        PLUGIN, COMMAND, DEFAULT_GAMEMODE, HARDCORE_DEATH, GAMEMODE_SWITCHER, UNKNOWN;
    }
}
