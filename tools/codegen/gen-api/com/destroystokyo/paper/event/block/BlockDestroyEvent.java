package com.destroystokyo.paper.event.block;

public class BlockDestroyEvent extends org.bukkit.event.block.BlockExpEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.block.data.BlockData newState = null;
    private boolean willDrop = false;
    private boolean playEffect = false;
    private org.bukkit.block.data.BlockData effectBlock = null;
    private boolean cancelled = false;
    public BlockDestroyEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.data.BlockData getEffectBlock() { throw new UnsupportedOperationException("stub"); }
    public void setEffectBlock(org.bukkit.block.data.BlockData p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.data.BlockData getNewState() { throw new UnsupportedOperationException("stub"); }
    public boolean willDrop() { throw new UnsupportedOperationException("stub"); }
    public void setWillDrop(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean playEffect() { throw new UnsupportedOperationException("stub"); }
    public void setPlayEffect(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
