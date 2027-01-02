package com.destroystokyo.paper.event.block;

import java.util.Objects;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.BlockEvent;
import org.bukkit.potion.PotionEffect;

public class BeaconEffectEvent extends BlockEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final boolean primary;
    private PotionEffect effect;
    private boolean cancelled;

    public BeaconEffectEvent(Block block, PotionEffect effect, Player player, boolean primary) {
        super(block);
        this.player = Objects.requireNonNull(player, "player");
        this.primary = primary;
        setEffect(effect);
    }
    public PotionEffect getEffect() { return effect; }
    public void setEffect(PotionEffect effect) { this.effect = Objects.requireNonNull(effect, "effect"); }
    public Player getPlayer() { return player; }
    public boolean isPrimary() { return primary; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
