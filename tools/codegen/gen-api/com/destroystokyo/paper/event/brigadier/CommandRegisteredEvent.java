package com.destroystokyo.paper.event.brigadier;

public class CommandRegisteredEvent<S extends com.destroystokyo.paper.brigadier.BukkitBrigadierCommandSource> extends org.bukkit.event.server.ServerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.lang.String commandLabel = null;
    private final org.bukkit.command.Command command = null;
    private final com.destroystokyo.paper.brigadier.BukkitBrigadierCommand<S> brigadierCommand = null;
    private final com.mojang.brigadier.tree.RootCommandNode<S> root = null;
    private final com.mojang.brigadier.tree.ArgumentCommandNode<S, java.lang.String> defaultArgs = null;
    private com.mojang.brigadier.tree.LiteralCommandNode<S> literal = null;
    private boolean rawCommand = false;
    private boolean cancelled = false;
    public CommandRegisteredEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getCommandLabel() { throw new UnsupportedOperationException("stub"); }
    public com.destroystokyo.paper.brigadier.BukkitBrigadierCommand<S> getBrigadierCommand() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.command.Command getCommand() { throw new UnsupportedOperationException("stub"); }
    public com.mojang.brigadier.tree.RootCommandNode<S> getRoot() { throw new UnsupportedOperationException("stub"); }
    public com.mojang.brigadier.tree.ArgumentCommandNode<S, java.lang.String> getDefaultArgs() { throw new UnsupportedOperationException("stub"); }
    public com.mojang.brigadier.tree.LiteralCommandNode<S> getLiteral() { throw new UnsupportedOperationException("stub"); }
    public void setLiteral(com.mojang.brigadier.tree.LiteralCommandNode<S> p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isRawCommand() { throw new UnsupportedOperationException("stub"); }
    public void setRawCommand(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
