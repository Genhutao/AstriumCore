package io.papermc.paper.event.packet;

public class UncheckedSignChangeEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final io.papermc.paper.math.BlockPosition editedBlockPosition = null;
    private final org.bukkit.block.sign.Side side = null;
    private final java.util.List<net.kyori.adventure.text.Component> lines = null;
    private boolean cancelled = false;
    public UncheckedSignChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.math.BlockPosition getEditedBlockPosition() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.sign.Side getSide() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<net.kyori.adventure.text.Component> lines() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
