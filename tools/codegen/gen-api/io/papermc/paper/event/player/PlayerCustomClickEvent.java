package io.papermc.paper.event.player;

public abstract class PlayerCustomClickEvent extends org.bukkit.event.Event {
    private final net.kyori.adventure.key.Key identifier = null;
    private final io.papermc.paper.connection.PlayerCommonConnection commonConnection = null;
    public PlayerCustomClickEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public final net.kyori.adventure.key.Key getIdentifier() { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.nbt.api.BinaryTagHolder getTag() { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.dialog.DialogResponseView getDialogResponseView() { throw new UnsupportedOperationException("stub"); }
    public final io.papermc.paper.connection.PlayerCommonConnection getCommonConnection() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
