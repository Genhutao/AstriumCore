package io.papermc.paper.event.player;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.potion.PotionEffectType;

/** Fired before a player applies the selected powers to a beacon. */
public class PlayerChangeBeaconEffectEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Block beacon;
    private PotionEffectType primary, secondary;
    private boolean cancelled, consume = true;

    public PlayerChangeBeaconEffectEvent(Player player, PotionEffectType primary,
                                          PotionEffectType secondary, Block beacon) {
        super(player);
        this.primary = primary;
        this.secondary = secondary;
        this.beacon = beacon;
    }
    public PotionEffectType getPrimary() { return primary; }
    public void setPrimary(PotionEffectType effect) { primary = effect; }
    public PotionEffectType getSecondary() { return secondary; }
    public void setSecondary(PotionEffectType effect) { secondary = effect; }
    public Block getBeacon() { return beacon; }
    public boolean willConsumeItem() { return consume; }
    public void setConsumeItem(boolean consume) { this.consume = consume; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
