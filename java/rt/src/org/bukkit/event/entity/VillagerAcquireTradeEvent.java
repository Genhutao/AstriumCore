package org.bukkit.event.entity;

import java.util.Objects;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.MerchantRecipe;

public class VillagerAcquireTradeEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private MerchantRecipe recipe;
    private boolean cancelled;

    public VillagerAcquireTradeEvent(AbstractVillager merchant, MerchantRecipe recipe) {
        super(merchant);
        this.recipe = Objects.requireNonNull(recipe);
    }

    @Override public AbstractVillager getEntity() { return (AbstractVillager) super.getEntity(); }
    public MerchantRecipe getRecipe() { return recipe; }
    public void setRecipe(MerchantRecipe recipe) { this.recipe = Objects.requireNonNull(recipe); }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
