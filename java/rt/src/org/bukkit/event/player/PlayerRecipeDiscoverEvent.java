package org.bukkit.event.player;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Raised once per newly learned, displayable recipe before sending the update. */
public class PlayerRecipeDiscoverEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final NamespacedKey recipe;
    private boolean notification;
    private boolean cancelled;

    public PlayerRecipeDiscoverEvent(Player player, NamespacedKey recipe, boolean showNotification) {
        super(player);
        this.recipe = recipe;
        this.notification = showNotification;
    }

    public NamespacedKey getRecipe() { return recipe; }
    public boolean shouldShowNotification() { return notification; }
    public void shouldShowNotification(boolean show) { notification = show; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancel) { cancelled = cancel; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
