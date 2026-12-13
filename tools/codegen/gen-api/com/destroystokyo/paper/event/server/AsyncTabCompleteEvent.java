package com.destroystokyo.paper.event.server;

public class AsyncTabCompleteEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.command.CommandSender sender = null;
    private final java.lang.String buffer = null;
    private final boolean isCommand = false;
    private final org.bukkit.Location location = null;
    private final java.util.List<com.destroystokyo.paper.event.server.AsyncTabCompleteEvent.Completion> completions = null;
    private final java.util.List<java.lang.String> stringCompletions = null;
    private boolean handled = false;
    private boolean cancelled = false;
    public AsyncTabCompleteEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.command.CommandSender getSender() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<java.lang.String> getCompletions() { throw new UnsupportedOperationException("stub"); }
    public void setCompletions(java.util.List<java.lang.String> p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.List<com.destroystokyo.paper.event.server.AsyncTabCompleteEvent.Completion> completions() { throw new UnsupportedOperationException("stub"); }
    public void completions(java.util.List<com.destroystokyo.paper.event.server.AsyncTabCompleteEvent.Completion> p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getBuffer() { throw new UnsupportedOperationException("stub"); }
    public boolean isCommand() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getLocation() { throw new UnsupportedOperationException("stub"); }
    public boolean isHandled() { throw new UnsupportedOperationException("stub"); }
    public void setHandled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    private static java.util.List<com.destroystokyo.paper.event.server.AsyncTabCompleteEvent.Completion> fromStrings(java.util.List<java.lang.String> p0) { throw new UnsupportedOperationException("stub"); }
    public static final class CompletionImpl implements com.destroystokyo.paper.event.server.AsyncTabCompleteEvent.Completion {
        private final java.lang.String suggestion = null;
        private final net.kyori.adventure.text.Component tooltip = null;
        public CompletionImpl() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public java.lang.String suggestion() { throw new UnsupportedOperationException("stub"); }
        public net.kyori.adventure.text.Component tooltip() { throw new UnsupportedOperationException("stub"); }
        public boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
        public int hashCode() { throw new UnsupportedOperationException("stub"); }
        public java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    }
    public interface Completion extends net.kyori.examination.Examinable {
        java.lang.String suggestion();
        net.kyori.adventure.text.Component tooltip();
        default java.util.stream.Stream<? extends net.kyori.examination.ExaminableProperty> examinableProperties() { throw new UnsupportedOperationException("stub"); }
        static com.destroystokyo.paper.event.server.AsyncTabCompleteEvent.Completion completion(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        static com.destroystokyo.paper.event.server.AsyncTabCompleteEvent.Completion completion(java.lang.String p0, net.kyori.adventure.text.Component p1) { throw new UnsupportedOperationException("stub"); }
    }
}
