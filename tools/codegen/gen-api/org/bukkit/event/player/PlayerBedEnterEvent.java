package org.bukkit.event.player;

public class PlayerBedEnterEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.Block bed = null;
    private final org.bukkit.event.player.PlayerBedEnterEvent.BedEnterResult bedEnterResult = null;
    private final io.papermc.paper.block.bed.BedEnterAction enterAction = null;
    private org.bukkit.event.Event.Result useBed = null;
    public PlayerBedEnterEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getBed() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerBedEnterEvent.BedEnterResult getBedEnterResult() { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.block.bed.BedEnterAction enterAction() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.Event.Result useBed() { throw new UnsupportedOperationException("stub"); }
    public void setUseBed(org.bukkit.event.Event.Result p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum BedEnterResult {
        OK, NOT_POSSIBLE_HERE, NOT_POSSIBLE_NOW, TOO_FAR_AWAY, OBSTRUCTED, NOT_SAFE, OTHER_PROBLEM, EXPLOSION;
    }
}
