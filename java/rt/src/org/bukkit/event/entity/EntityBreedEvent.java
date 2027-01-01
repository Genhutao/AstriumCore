package org.bukkit.event.entity;

import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;

/** The child is available to listeners before it is added to the world. */
public class EntityBreedEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final LivingEntity mother;
    private final LivingEntity father;
    private final LivingEntity breeder;
    private final ItemStack bredWith;
    private int experience;
    private boolean cancelled;

    public EntityBreedEvent(LivingEntity child, LivingEntity mother, LivingEntity father,
                            LivingEntity breeder, ItemStack bredWith, int experience) {
        super(child);
        this.mother = mother;
        this.father = father;
        this.breeder = breeder;
        this.bredWith = bredWith;
        this.experience = experience;
    }

    @Override public LivingEntity getEntity() { return (LivingEntity)entity; }
    public LivingEntity getMother() { return mother; }
    public LivingEntity getFather() { return father; }
    public LivingEntity getBreeder() { return breeder; }
    public ItemStack getBredWith() { return bredWith; }
    public int getExperience() { return experience; }
    public void setExperience(int value) {
        if (value < 0) throw new IllegalArgumentException("Experience cannot be negative");
        experience = value;
    }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
