package org.bukkit.event.entity;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ThrownExpBottle;
import org.bukkit.event.HandlerList;

/** Bukkit's post-impact experience and splash settings, with separate handlers. */
public class ExpBottleEvent extends ProjectileHitEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private int experience;
    private boolean show = true;

    public ExpBottleEvent(ThrownExpBottle bottle, int experience) {
        this(bottle, null, null, null, experience);
    }

    public ExpBottleEvent(ThrownExpBottle bottle, Entity target, Block block, BlockFace face, int experience) {
        super(bottle, target, block, face);
        this.experience = experience;
    }

    @Override public ThrownExpBottle getEntity() { return (ThrownExpBottle) super.getEntity(); }
    public int getExperience() { return experience; }
    public void setExperience(int value) { experience = value; }
    public boolean getShowEffect() { return show; }
    public void setShowEffect(boolean value) { show = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
