package com.destroystokyo.paper.event.entity;

import org.bukkit.entity.Egg;
import org.bukkit.entity.EntityType;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

public class ThrownEggHatchEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Egg egg;
    private boolean hatching;
    private byte count;
    private EntityType type;

    public ThrownEggHatchEvent(Egg egg, boolean hatching, byte count, EntityType type) {
        this.egg = egg;
        this.hatching = hatching;
        this.count = count;
        this.type = type;
    }

    public Egg getEgg() { return egg; }
    public boolean isHatching() { return hatching; }
    public void setHatching(boolean value) { hatching = value; }
    public byte getNumHatches() { return count; }
    public void setNumHatches(byte value) { count = value; }
    public EntityType getHatchingType() { return type; }
    public void setHatchingType(EntityType value) {
        if (value == null || !value.isSpawnable()) throw new IllegalArgumentException("Unspawnable entity type");
        type = value;
    }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
