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
    final VillagerBook resident;
    private TradeMenu trader;
    private int reputation, hero = -1;
    private long revision = 1;
    private byte[] wire;

    public McMerchant(Component title) { this(title, null); }

    McMerchant(Component title, VillagerBook resident) {
        this.resident = resident;
        this.title = title == null ? Component.translatable("entity.minecraft.villager") : title;
    }

    static McMerchant resolve(Merchant merchant) {
        if (merchant instanceof McMerchant result) return result;
        if (merchant instanceof org.bukkit.entity.Villager actor) return VillagerTrades.resolve(actor);
        throw new IllegalArgumentException("Expected a server merchant");
    }

    @Override public synchronized List<MerchantRecipe> getRecipes() { return recipes; }
    @Override public synchronized int getRecipeCount() { return recipes.size(); }
    @Override public synchronized MerchantRecipe getRecipe(int index) { return recipes.get(index); }
    @Override public synchronized void setRecipes(List<MerchantRecipe> list) {
        replace(liveCopies(list));
    }
    private List<MerchantRecipe> liveCopies(List<MerchantRecipe> list) {
        if (list.size() > MAX_OFFERS) throw new IllegalArgumentException("Too many offers");
        var next = new ArrayList<MerchantRecipe>(list.size());
        for (var recipe : list) next.add(new Live(Objects.requireNonNull(recipe, "recipe")));
        return List.copyOf(next);
    }
    @Override public synchronized void setRecipe(int index, MerchantRecipe recipe) {
        var next = new ArrayList<>(recipes);
        next.set(index, new Live(Objects.requireNonNull(recipe, "recipe")));
        replace(next);
    }
    private void replace(List<MerchantRecipe> next) {
        var prepared = List.copyOf(next);
        var bytes = encode(prepared);
        if (resident != null) resident.save(prepared);
        recipes = prepared;
        changed();
        wire = bytes;
    }

    // The caller holds this book's monitor and has committed the same offers
    // to the native record. No event or second disk write on load/restock.
    void load(List<MerchantRecipe> offers) {
        var next = liveCopies(offers);
        var bytes = encode(next);
        recipes = next;
        changed();
        wire = bytes;
    }
    private byte[] encode(List<MerchantRecipe> values) {
        return resident == null ? TradeWire.offers(values, 0, 0, false)
                : TradeWire.offers(values, resident.state.level(), resident.state.experience(), true);
    }
    void charge(MerchantRecipe source, int increase) {
        if (increase > 0) ((Live) source).charge(increase);
        if (increase > 0 || resident != null) changed();
    }
    synchronized TradeMenu view() { return trader; }

    @Override public synchronized boolean isTrading() { return trader != null; }
    @Override public synchronized HumanEntity getTrader() { return trader == null ? null : trader.player; }
    synchronized boolean acquire(TradeMenu view) {
        if (trader != null) return false;
        if (resident != null) {
            if (!resident.begin(view)) return false;
            reputation = resident.reputation(view.player.getUniqueId());
            var effect = view.player.getPotionEffect(org.bukkit.potion.PotionEffectType.HERO_OF_THE_VILLAGE);
            hero = effect == null ? -1 : effect.getAmplifier();
            changed();
        }
        trader = view;
        return true;
    }
    synchronized void release(TradeMenu view) {
        if (trader != view) return;
        trader = null;
        if (resident != null) {
            reputation = 0;
            hero = -1;
            changed();
            resident.end();
        }
    }

    long revision() { return revision; }
    void changed() {
        wire = null;
        if (++revision <= 0) revision = 1;
    }
    byte[] offers() {
        if (wire == null) wire = encode(recipes);
        return wire;
    }

    /** Public recipes stay live. Plugin mutations invalidate both cached packets and outstanding plans. */
    private final class Live extends MerchantRecipe {
        Live(MerchantRecipe original) { super(original); }
        void charge(int increase) { super.setUses(getUses() + increase); }
        @Override public int getSpecialPrice() {
            if (resident == null || shouldIgnoreDiscounts()) return super.getSpecialPrice();
            int discount = (int) Math.floor(reputation * getPriceMultiplier());
            if (hero >= 0 && !getIngredients().isEmpty())
                discount += Math.max(1, (int) Math.floor(getIngredients().get(0).getAmount() * (.3 + .0625 * hero)));
            return Math.clamp((long) super.getSpecialPrice() - discount, -1_000_000, 1_000_000);
        }

        private void edit(java.util.function.Consumer<MerchantRecipe> operation) {
            synchronized (McMerchant.this) {
                var copy = new MerchantRecipe(this);
                operation.accept(copy);
                int index = recipes.indexOf(this);
                if (index >= 0) {
                    var next = new ArrayList<>(recipes);
                    next.set(index, copy);
                    encode(next);
                    if (resident != null) resident.save(next);
                }
                super.setIngredients(copy.getIngredients());
                super.setUses(copy.getUses());
                super.setMaxUses(copy.getMaxUses());
                super.setPriceMultiplier(copy.getPriceMultiplier());
                super.setDemand(copy.getDemand());
                super.setSpecialPrice(copy.getSpecialPrice());
                super.setExperienceReward(copy.hasExperienceReward());
                super.setVillagerExperience(copy.getVillagerExperience());
                super.setIgnoreDiscounts(copy.shouldIgnoreDiscounts());
                if (index >= 0) changed();
            }
        }
        @Override public void addIngredient(ItemStack value) { edit(r -> r.addIngredient(value)); }
        @Override public void removeIngredient(int value) { edit(r -> r.removeIngredient(value)); }
        @Override public void setIngredients(List<ItemStack> value) { edit(r -> r.setIngredients(value)); }
        @Override public void setDemand(int value) { edit(r -> r.setDemand(value)); }
        @Override public void setSpecialPrice(int value) { edit(r -> r.setSpecialPrice(value)); }
        @Override public void setUses(int value) { edit(r -> r.setUses(value)); }
        @Override public void setMaxUses(int value) { edit(r -> r.setMaxUses(value)); }
        @Override public void setExperienceReward(boolean value) { edit(r -> r.setExperienceReward(value)); }
        @Override public void setVillagerExperience(int value) { edit(r -> r.setVillagerExperience(value)); }
        @Override public void setPriceMultiplier(float value) { edit(r -> r.setPriceMultiplier(value)); }
        @Override public void setIgnoreDiscounts(boolean value) { edit(r -> r.setIgnoreDiscounts(value)); }
    }
}
