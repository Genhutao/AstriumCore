package org.bukkit.event.player;

import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;

@SuppressWarnings("deprecation")
public class PlayerPickupArrowEvent extends PlayerPickupItemEvent {
    private final AbstractArrow arrow;
    public PlayerPickupArrowEvent(Player player, Item item, AbstractArrow arrow) {
        super(player, item, 0);
        this.arrow = arrow;
    }
    public AbstractArrow getArrow() { return arrow; }
    // The runtime checks for a concrete dispatch source at registration.
    // Keep the shared parent list used by real Paper plugins.
    public static org.bukkit.event.HandlerList getHandlerList() { return PlayerPickupItemEvent.getHandlerList(); }
}
