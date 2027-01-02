package org.bukkit.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.meta.BookMeta;

public class PlayerEditBookEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final int slot;
    private final BookMeta previous;
    private BookMeta proposed;
    private boolean signing;
    private boolean cancelled;

    public PlayerEditBookEvent(Player player, int slot, BookMeta previous, BookMeta proposed, boolean signing) {
        super(player);
        this.slot = slot;
        this.previous = previous.clone();
        this.proposed = proposed.clone();
        this.signing = signing;
    }

    public BookMeta getPreviousBookMeta() { return previous.clone(); }
    public BookMeta getNewBookMeta() { return proposed.clone(); }
    public void setNewBookMeta(BookMeta meta) {
        if (meta == null) throw new IllegalArgumentException("Book meta cannot be null");
        proposed = meta.clone();
    }
    public int getSlot() { return slot; }
    public boolean isSigning() { return signing; }
    public void setSigning(boolean value) { signing = value; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
