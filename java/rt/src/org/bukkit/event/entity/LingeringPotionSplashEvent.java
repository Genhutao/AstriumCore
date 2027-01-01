package org.bukkit.event.entity;

import java.util.Objects;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.event.HandlerList;

public class LingeringPotionSplashEvent extends ProjectileHitEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final AreaEffectCloud cloud;
    private boolean allowEmpty;

    public LingeringPotionSplashEvent(ThrownPotion potion, AreaEffectCloud cloud) {
        this(potion, null, null, null, cloud);
    }
    public LingeringPotionSplashEvent(ThrownPotion potion, Entity hit, Block block, BlockFace face, AreaEffectCloud cloud) {
        super(potion, hit, block, face);
        this.cloud = Objects.requireNonNull(cloud);
    }
    @Override public ThrownPotion getEntity() { return (ThrownPotion) entity; }
    public AreaEffectCloud getAreaEffectCloud() { return cloud; }
    public void allowsEmptyCreation(boolean allow) { allowEmpty = allow; }
    public boolean allowsEmptyCreation() { return allowEmpty; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
