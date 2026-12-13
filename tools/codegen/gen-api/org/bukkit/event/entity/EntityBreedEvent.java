package org.bukkit.event.entity;

public class EntityBreedEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.LivingEntity mother = null;
    private final org.bukkit.entity.LivingEntity father = null;
    private final org.bukkit.entity.LivingEntity breeder = null;
    private final org.bukkit.inventory.ItemStack bredWith = null;
    private int experience = 0;
    private boolean cancelled = false;
    public EntityBreedEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getMother() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getFather() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getBreeder() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getBredWith() { throw new UnsupportedOperationException("stub"); }
    public int getExperience() { throw new UnsupportedOperationException("stub"); }
    public void setExperience(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
