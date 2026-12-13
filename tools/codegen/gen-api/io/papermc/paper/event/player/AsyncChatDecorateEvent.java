package io.papermc.paper.event.player;

public class AsyncChatDecorateEvent extends org.bukkit.event.server.ServerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Player player = null;
    private final net.kyori.adventure.text.Component originalMessage = null;
    private net.kyori.adventure.text.Component result = null;
    private boolean cancelled = false;
    public AsyncChatDecorateEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player player() { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component originalMessage() { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component result() { throw new UnsupportedOperationException("stub"); }
    public void result(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
