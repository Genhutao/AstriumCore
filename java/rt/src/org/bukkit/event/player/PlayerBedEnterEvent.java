package org.bukkit.event.player;

import io.papermc.paper.block.bed.BedEnterAction;
import io.papermc.paper.block.bed.BedRuleResult;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class PlayerBedEnterEvent extends PlayerEvent implements Cancellable {
    public enum BedEnterResult {
        OK, NOT_POSSIBLE_HERE, NOT_POSSIBLE_NOW, TOO_FAR_AWAY, OBSTRUCTED, NOT_SAFE, OTHER_PROBLEM, EXPLOSION
    }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Block bed;
    private final BedEnterResult result;
    private final BedEnterAction action;
    private Result use = Result.DEFAULT;

    public PlayerBedEnterEvent(Player player, Block bed, BedEnterResult result, BedEnterAction action) {
        super(player);
        this.bed = bed;
        this.result = result;
        this.action = action;
    }

    public Block getBed() { return bed; }
    public BedEnterResult getBedEnterResult() { return result; }
    public BedEnterAction enterAction() { return action; }
    public Result useBed() { return use; }
    public void setUseBed(Result value) { use = java.util.Objects.requireNonNull(value); }
    @Override public boolean isCancelled() {
        return use == Result.DENY || (use == Result.DEFAULT && action.canSleep() != BedRuleResult.ALLOWED);
    }
    @Override public void setCancelled(boolean cancelled) {
        if (cancelled) use = Result.DENY;
        else if (use == Result.DENY) use = Result.DEFAULT;
    }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
