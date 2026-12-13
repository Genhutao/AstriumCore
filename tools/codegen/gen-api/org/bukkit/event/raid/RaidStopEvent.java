package org.bukkit.event.raid;

public class RaidStopEvent extends org.bukkit.event.raid.RaidEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.raid.RaidStopEvent.Reason reason = null;
    public RaidStopEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.raid.RaidStopEvent.Reason getReason() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Reason {
        PEACE, TIMEOUT, FINISHED, UNSPAWNABLE, NOT_IN_VILLAGE;
    }
}
