package com.destroystokyo.paper.event.brigadier;

public class AsyncPlayerSendSuggestionsEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private com.mojang.brigadier.suggestion.Suggestions suggestions = null;
    private final java.lang.String buffer = null;
    private boolean cancelled = false;
    public AsyncPlayerSendSuggestionsEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getBuffer() { throw new UnsupportedOperationException("stub"); }
    public com.mojang.brigadier.suggestion.Suggestions getSuggestions() { throw new UnsupportedOperationException("stub"); }
    public void setSuggestions(com.mojang.brigadier.suggestion.Suggestions p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
