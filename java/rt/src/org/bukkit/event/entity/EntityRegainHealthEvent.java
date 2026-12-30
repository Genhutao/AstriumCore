package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class EntityRegainHealthEvent extends EntityEvent implements Cancellable {
    public enum RegainReason {
        REGEN, SATIATED, EATING, ENDER_CRYSTAL, MAGIC, MAGIC_REGEN, WITHER_SPAWN, WITHER, CUSTOM
    }

    private static final HandlerList HANDLERS = new HandlerList();
    private final RegainReason reason;
    private final boolean fast;
    private double amount;

    public EntityRegainHealthEvent(Entity entity, double amount, RegainReason reason) {
        this(entity, amount, reason, false);
    }

    public EntityRegainHealthEvent(Entity entity, double amount, RegainReason reason, boolean fast) {
        super(entity);
        this.amount = amount;
        this.reason = reason;
        this.fast = fast;
    }

    public double getAmount() { return amount; }
    public void setAmount(double amount) { this.amount = amount; }
    public RegainReason getRegainReason() { return reason; }
    public boolean isFastRegen() { return fast; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
