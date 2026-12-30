package org.bukkit.event.player;

import org.bukkit.Input;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

public class PlayerInputEvent extends PlayerEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Input input;

    public PlayerInputEvent(Player player, Input input) {
        super(player);
        this.input = input;
    }

    public Input getInput() { return input; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
