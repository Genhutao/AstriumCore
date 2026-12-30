package org.bukkit.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.entity.Entity;

public class PlayerExpChangeEvent extends PlayerEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Entity source;
    private int amount;

    public PlayerExpChangeEvent(Player player, int amount) {
        this(player, null, amount);
    }

    public PlayerExpChangeEvent(Player player, Entity source, int amount) {
        super(player);
        this.source = source;
        this.amount = amount;
    }

    public Entity getSource() { return source; }
    public int getAmount() { return amount; }
    public void setAmount(int amount) { this.amount = amount; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
