package io.papermc.paper.event.player;

import io.papermc.paper.block.bed.BedEnterAction;
import net.kyori.adventure.text.Component;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

public class PlayerBedFailEnterEvent extends PlayerEvent implements Cancellable {
    public enum FailReason {
        NOT_POSSIBLE_HERE, NOT_POSSIBLE_NOW, TOO_FAR_AWAY, OBSTRUCTED, OTHER_PROBLEM, NOT_SAFE, EXPLOSION
    }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Block bed;
    private final FailReason reason;
    private final BedEnterAction action;
    private boolean explode;
    private Component message;

    public PlayerBedFailEnterEvent(Player player, FailReason reason, Block bed, boolean explode,
                                   Component message, BedEnterAction action) {
        super(player);
        this.reason = reason;
        this.bed = bed;
        this.explode = explode;
        this.message = message;
        this.action = action;
    }

    public FailReason getFailReason() { return reason; }
    public BedEnterAction enterAction() { return action; }
    public Block getBed() { return bed; }
    public boolean getWillExplode() { return explode; }
    public void setWillExplode(boolean value) { explode = value; }
    public Component getMessage() { return message; }
    public void setMessage(Component value) { message = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
