package org.bukkit.event.block;

public class SignChangeEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Player player = null;
    private final java.util.List<net.kyori.adventure.text.Component> adventure$lines = null;
    private final org.bukkit.block.sign.Side side = null;
    private boolean cancelled = false;
    public SignChangeEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<net.kyori.adventure.text.Component> lines() { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component line(int p0) throws java.lang.IndexOutOfBoundsException { throw new UnsupportedOperationException("stub"); }
    public void line(int p0, net.kyori.adventure.text.Component p1) throws java.lang.IndexOutOfBoundsException { throw new UnsupportedOperationException("stub"); }
    public java.lang.String[] getLines() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getLine(int p0) throws java.lang.IndexOutOfBoundsException { throw new UnsupportedOperationException("stub"); }
    public void setLine(int p0, java.lang.String p1) throws java.lang.IndexOutOfBoundsException { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.sign.Side getSide() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
