package io.papermc.paper.event.world;

public class WorldGameRuleChangeEvent extends org.bukkit.event.world.WorldEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.command.CommandSender commandSender = null;
    protected final org.bukkit.GameRule<?> gameRule = null;
    private java.lang.String value = null;
    private boolean cancelled = false;
    public WorldGameRuleChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.command.CommandSender getCommandSender() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.GameRule<?> getGameRule() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getValue() { throw new UnsupportedOperationException("stub"); }
    public void setValue(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
