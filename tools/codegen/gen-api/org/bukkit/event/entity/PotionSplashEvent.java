package org.bukkit.event.entity;

public class PotionSplashEvent extends org.bukkit.event.entity.ProjectileHitEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    protected final java.util.Map<org.bukkit.entity.LivingEntity, java.lang.Double> affectedEntities = null;
    private boolean cancelled = false;
    public PotionSplashEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.ThrownPotion getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.ThrownPotion getPotion() { throw new UnsupportedOperationException("stub"); }
    public java.util.Collection<org.bukkit.entity.LivingEntity> getAffectedEntities() { throw new UnsupportedOperationException("stub"); }
    public double getIntensity(org.bukkit.entity.LivingEntity p0) { throw new UnsupportedOperationException("stub"); }
    public void setIntensity(org.bukkit.entity.LivingEntity p0, double p1) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
