package com.destroystokyo.paper.event.brigadier;

public class AsyncPlayerSendCommandsEvent<S extends io.papermc.paper.command.brigadier.CommandSourceStack> extends org.bukkit.event.player.PlayerEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final com.mojang.brigadier.tree.RootCommandNode<S> node = null;
    private final boolean hasFiredAsync = false;
    public AsyncPlayerSendCommandsEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public com.mojang.brigadier.tree.RootCommandNode<S> getCommandNode() { throw new UnsupportedOperationException("stub"); }
    public boolean hasFiredAsync() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
