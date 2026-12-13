package io.papermc.paper.event.player;

public abstract class AbstractChatEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private final java.util.Set<net.kyori.adventure.audience.Audience> viewers = null;
    private final net.kyori.adventure.text.Component originalMessage = null;
    private final net.kyori.adventure.chat.SignedMessage signedMessage = null;
    private io.papermc.paper.chat.ChatRenderer renderer = null;
    private net.kyori.adventure.text.Component message = null;
    private boolean cancelled = false;
    public AbstractChatEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public final java.util.Set<net.kyori.adventure.audience.Audience> viewers() { throw new UnsupportedOperationException("stub"); }
    public final void renderer(io.papermc.paper.chat.ChatRenderer p0) { throw new UnsupportedOperationException("stub"); }
    public final io.papermc.paper.chat.ChatRenderer renderer() { throw new UnsupportedOperationException("stub"); }
    public final net.kyori.adventure.text.Component message() { throw new UnsupportedOperationException("stub"); }
    public final void message(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public final net.kyori.adventure.text.Component originalMessage() { throw new UnsupportedOperationException("stub"); }
    public final net.kyori.adventure.chat.SignedMessage signedMessage() { throw new UnsupportedOperationException("stub"); }
    public final boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public final void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
}
