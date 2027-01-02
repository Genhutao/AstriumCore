package com.mcchajian.rt.inventory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantRecipe;

/** One book of offers, with at most one active trading session. */
public final class McMerchant implements Merchant {
    static final int MAX_OFFERS = 255;
    final Component title;
    private List<MerchantRecipe> recipes = List.of();
    private TradeMenu trader;
    private long revision = 1;
    private byte[] wire;

    public McMerchant(Component title) {
        this.title = title == null ? Component.translatable("entity.minecraft.villager") : title;
    }

    static McMerchant resolve(Merchant merchant) {
        if (merchant instanceof McMerchant result) return result;
        throw new IllegalArgumentException("Expected a server merchant");
    }

    @Override public synchronized List<MerchantRecipe> getRecipes() { return recipes; }
    @Override public synchronized int getRecipeCount() { return recipes.size(); }
    @Override public synchronized MerchantRecipe getRecipe(int index) { return recipes.get(index); }
    @Override public synchronized void setRecipes(List<MerchantRecipe> list) {
        if (list.size() > MAX_OFFERS) throw new IllegalArgumentException("Too many offers");
        var next = new ArrayList<MerchantRecipe>(list.size());
        for (var recipe : list) next.add(new Live(Objects.requireNonNull(recipe, "recipe")));
        replace(next);
    }
    @Override public synchronized void setRecipe(int index, MerchantRecipe recipe) {
        var next = new ArrayList<>(recipes);
        next.set(index, new Live(Objects.requireNonNull(recipe, "recipe")));
        replace(next);
    }
    private void replace(List<MerchantRecipe> next) {
        byte[] bytes = TradeWire.offers(next, 0, 0, false);
        recipes = List.copyOf(next);
        changed();
        wire = bytes;
    }

    @Override public synchronized boolean isTrading() { return trader != null; }
    @Override public synchronized HumanEntity getTrader() { return trader == null ? null : trader.player; }
    synchronized boolean acquire(TradeMenu view) {
        if (trader != null) return false;
        trader = view;
        return true;
    }
    synchronized void release(TradeMenu view) {
        if (trader == view) trader = null;
    }

    long revision() { return revision; }
    void changed() {
        wire = null;
        if (++revision <= 0) revision = 1;
    }
    byte[] offers() {
        if (wire == null) wire = TradeWire.offers(recipes, 0, 0, false);
        return wire;
    }

    /** Public recipes stay live. Plugin mutations invalidate both cached packets and outstanding plans. */
    private final class Live extends MerchantRecipe {
        Live(MerchantRecipe original) { super(original); }
        @Override public void addIngredient(ItemStack value) {
            synchronized (McMerchant.this) { super.addIngredient(value); changed(); }
        }
        @Override public void removeIngredient(int slot) {
            synchronized (McMerchant.this) { super.removeIngredient(slot); changed(); }
        }
        @Override public void setIngredients(List<ItemStack> value) {
            synchronized (McMerchant.this) {
                var staged = new MerchantRecipe(this);
                staged.setIngredients(value);
                super.setIngredients(staged.getIngredients());
                changed();
            }
        }
        @Override public void setDemand(int value) {
            synchronized (McMerchant.this) { super.setDemand(value); changed(); }
        }
        @Override public void setSpecialPrice(int value) {
            synchronized (McMerchant.this) { super.setSpecialPrice(value); changed(); }
        }
        @Override public void setUses(int value) {
            synchronized (McMerchant.this) { super.setUses(value); changed(); }
        }
        @Override public void setMaxUses(int value) {
            synchronized (McMerchant.this) { super.setMaxUses(value); changed(); }
        }
        @Override public void setExperienceReward(boolean value) {
            synchronized (McMerchant.this) { super.setExperienceReward(value); changed(); }
        }
        @Override public void setVillagerExperience(int value) {
            synchronized (McMerchant.this) { super.setVillagerExperience(value); changed(); }
        }
        @Override public void setPriceMultiplier(float value) {
            synchronized (McMerchant.this) { super.setPriceMultiplier(value); changed(); }
        }
        @Override public void setIgnoreDiscounts(boolean value) {
            synchronized (McMerchant.this) { super.setIgnoreDiscounts(value); changed(); }
        }
    }
}
