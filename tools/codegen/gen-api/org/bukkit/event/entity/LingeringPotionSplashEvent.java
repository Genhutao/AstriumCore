package org.bukkit.event.entity;

public class LingeringPotionSplashEvent extends org.bukkit.event.entity.ProjectileHitEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.AreaEffectCloud effectCloud = null;
    private boolean allowEmptyAreaEffectCreation = false;
    private boolean cancelled = false;
    public LingeringPotionSplashEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.ThrownPotion getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.AreaEffectCloud getAreaEffectCloud() { throw new UnsupportedOperationException("stub"); }
    public void allowsEmptyCreation(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean allowsEmptyCreation() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
