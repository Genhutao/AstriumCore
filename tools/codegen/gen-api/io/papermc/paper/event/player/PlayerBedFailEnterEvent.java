package io.papermc.paper.event.player;

public class PlayerBedFailEnterEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final io.papermc.paper.event.player.PlayerBedFailEnterEvent.FailReason failReason = null;
    private final org.bukkit.block.Block bed = null;
    private final io.papermc.paper.block.bed.BedEnterAction enterAction = null;
    private boolean willExplode = false;
    private net.kyori.adventure.text.Component message = null;
    private boolean cancelled = false;
    public PlayerBedFailEnterEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.event.player.PlayerBedFailEnterEvent.FailReason getFailReason() { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.block.bed.BedEnterAction enterAction() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getBed() { throw new UnsupportedOperationException("stub"); }
    public boolean getWillExplode() { throw new UnsupportedOperationException("stub"); }
    public void setWillExplode(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component getMessage() { throw new UnsupportedOperationException("stub"); }
    public void setMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum FailReason {
        NOT_POSSIBLE_HERE, NOT_POSSIBLE_NOW, TOO_FAR_AWAY, OBSTRUCTED, OTHER_PROBLEM, NOT_SAFE, EXPLOSION;
    }
}
