package org.bukkit.event.entity;

import org.bukkit.entity.HumanEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;

public class FoodLevelChangeEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ItemStack item;
    private int level;

    public FoodLevelChangeEvent(HumanEntity player, int level) {
        this(player, level, null);
    }

    public FoodLevelChangeEvent(HumanEntity player, int level, ItemStack item) {
        super(player);
        this.level = level;
        this.item = item == null ? null : item.clone();
    }

    @Override public HumanEntity getEntity() { return (HumanEntity) entity; }
    public ItemStack getItem() { return item == null ? null : item.clone(); }
    public int getFoodLevel() { return level; }
    public void setFoodLevel(int level) { this.level = Math.max(0, level); }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
