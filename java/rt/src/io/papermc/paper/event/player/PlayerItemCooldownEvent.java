package io.papermc.paper.event.player;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;

/** Shares the group cooldown event's handler list, as in Paper. */
public class PlayerItemCooldownEvent extends PlayerItemGroupCooldownEvent {
    private final Material type;

    public PlayerItemCooldownEvent(Player player, Material type, NamespacedKey group, int ticks) {
        super(player, group, ticks);
        this.type = type;
    }

    public Material getType() { return type; }
    public static org.bukkit.event.HandlerList getHandlerList() {
        return PlayerItemGroupCooldownEvent.getHandlerList();
    }
}
