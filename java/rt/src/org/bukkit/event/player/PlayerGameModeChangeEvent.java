package org.bukkit.event.player;

import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class PlayerGameModeChangeEvent extends PlayerEvent implements Cancellable {
    public enum Cause { PLUGIN, COMMAND, DEFAULT_GAMEMODE, HARDCORE_DEATH, GAMEMODE_SWITCHER, UNKNOWN }

    private static final HandlerList HANDLERS = new HandlerList();
    private final GameMode newGameMode;
    private final Cause cause;
    private Component cancelMessage;
    private boolean cancelled;

    public PlayerGameModeChangeEvent(Player player, GameMode newGameMode) {
        this(player, newGameMode, Cause.UNKNOWN, null);
    }

    public PlayerGameModeChangeEvent(Player player, GameMode newGameMode, Cause cause, Component cancelMessage) {
        super(player);
        this.newGameMode = newGameMode;
        this.cause = cause;
        this.cancelMessage = cancelMessage;
    }

    public GameMode getNewGameMode() { return newGameMode; }
    public Cause getCause() { return cause; }
    public Component cancelMessage() { return cancelMessage; }
    public void cancelMessage(Component message) { cancelMessage = message; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
