package org.bukkit.event.entity;

public class PigZapEvent extends com.destroystokyo.paper.event.entity.EntityZapEvent implements org.bukkit.event.Cancellable {
    private final org.bukkit.entity.PigZombie zombifiedPiglin = null;
    private final org.bukkit.entity.LightningStrike bolt = null;
    private boolean cancelled = false;
    public PigZapEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Pig getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LightningStrike getLightning() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.PigZombie getPigZombie() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
}
