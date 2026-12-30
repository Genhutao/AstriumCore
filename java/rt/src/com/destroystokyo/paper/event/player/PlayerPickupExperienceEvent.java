package com.destroystokyo.paper.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.Cancellable;

public class PlayerPickupExperienceEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ExperienceOrb orb;

    public PlayerPickupExperienceEvent(Player player, ExperienceOrb orb) {
        super(player);
        this.orb = orb;
    }

    public ExperienceOrb getExperienceOrb() { return orb; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
