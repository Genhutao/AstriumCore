package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

public class EntityShootBowEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ItemStack bow;
    private final ItemStack consumable;
    private final EquipmentSlot hand;
    private final float force;
    private Entity projectile;
    private boolean cancelled;
    private boolean consume;

    public EntityShootBowEvent(LivingEntity entity, ItemStack bow, Entity projectile, float force) {
        this(entity, bow, null, projectile, force);
    }

    public EntityShootBowEvent(LivingEntity entity, ItemStack bow, ItemStack consumable,
                               Entity projectile, float force) {
        this(entity, bow, consumable, projectile, EquipmentSlot.HAND, force, true);
    }

    public EntityShootBowEvent(LivingEntity entity, ItemStack bow, ItemStack consumable,
                               Entity projectile, EquipmentSlot hand, float force, boolean consume) {
        super(entity);
        this.bow = bow;
        this.consumable = consumable;
        this.projectile = projectile;
        this.hand = hand;
        this.force = force;
        this.consume = consume;
    }

    @Override public LivingEntity getEntity() { return (LivingEntity) entity; }
    public ItemStack getBow() { return bow; }
    public ItemStack getConsumable() { return consumable; }
    public Entity getProjectile() { return projectile; }
    public void setProjectile(Entity value) { projectile = value; }
    public EquipmentSlot getHand() { return hand; }
    public float getForce() { return force; }
    public boolean shouldConsumeItem() { return consume; }
    public void setConsumeItem(boolean value) { consume = value; }
    @Deprecated public ItemStack getArrowItem() { return consumable; }
    @Deprecated public void setConsumeArrow(boolean value) { setConsumeItem(value); }
    @Deprecated public boolean getConsumeArrow() { return shouldConsumeItem(); }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
