package io.papermc.paper.event.entity;

import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

public class EntityLoadCrossbowEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ItemStack crossbow;
    private final EquipmentSlot hand;
    private boolean cancelled, consume = true;

    public EntityLoadCrossbowEvent(LivingEntity shooter, ItemStack crossbow, EquipmentSlot hand) {
        super(shooter);
        this.crossbow = crossbow;
        this.hand = hand;
    }

    @Override public LivingEntity getEntity() { return (LivingEntity) entity; }
    public ItemStack getCrossbow() { return crossbow; }
    public EquipmentSlot getHand() { return hand; }
    public boolean shouldConsumeItem() { return consume; }
    public void setConsumeItem(boolean value) { consume = value; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
