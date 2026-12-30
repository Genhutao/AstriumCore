package org.bukkit.event.world;

import org.bukkit.World;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class TimeSkipEvent extends WorldEvent implements Cancellable {
    public enum SkipReason { COMMAND, CUSTOM, NIGHT_SKIP }

    private static final HandlerList HANDLERS = new HandlerList();
    private final SkipReason reason;
    private long amount;

    public TimeSkipEvent(World world, SkipReason reason, long amount) {
        super(world);
        this.reason = reason;
        this.amount = amount;
    }

    public SkipReason getSkipReason() { return reason; }
    public long getSkipAmount() { return amount; }
    public void setSkipAmount(long value) { amount = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
