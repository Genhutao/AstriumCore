// ============================================================================
//  org.bukkit.inventory.MerchantRecipe —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（7 个构造器 + 24 个方法）；实现逐方法对照
//  paper-api 字节码（不可变/防御性拷贝语义 + 村民价格调整公式）。
// ============================================================================
package org.bukkit.inventory;

import java.util.ArrayList;
import java.util.List;

import com.google.common.base.Preconditions;
import org.bukkit.Material;
import org.bukkit.util.NumberConversions;

/**
 * 村民交易配方——<b>真实实现</b>（生成壳 24 个方法全部 UOE）。
 *
 * <p>值对象：产物/原料在进出时 clone；最多 2 个原料；
 * {@link #getAdjustedIngredient1()} 按 paper-api 同一公式（demand × priceMultiplier
 * 的向下取整加成 + specialPrice，夹在 [1, maxStackSize]）计算调整后价格。
 */
public class MerchantRecipe implements Recipe {

    private ItemStack result;
    private List<ItemStack> ingredients = new ArrayList<>();
    private int uses;
    private int maxUses;
    private boolean experienceReward;
    private int specialPrice;
    private int demand;
    private int villagerExperience;
    private float priceMultiplier;
    private boolean ignoreDiscounts;

    public MerchantRecipe(final ItemStack result, final int maxUses) {
        this(result, 0, maxUses, false);
    }

    /** 拷贝构造（paper-api 同签名；深拷贝产物与原料）。 */
    public MerchantRecipe(final MerchantRecipe recipe) {
        this.ignoreDiscounts = recipe.ignoreDiscounts;
        this.result = recipe.result.clone();
        this.uses = recipe.uses;
        this.maxUses = recipe.maxUses;
        this.experienceReward = recipe.experienceReward;
        this.villagerExperience = recipe.villagerExperience;
        this.priceMultiplier = recipe.priceMultiplier;
        this.demand = recipe.demand;
        this.specialPrice = recipe.specialPrice;
        this.ingredients = new ArrayList<>();
        for (final ItemStack item : recipe.ingredients) {
            this.ingredients.add(item.clone());
        }
    }

    public MerchantRecipe(final ItemStack result, final int uses, final int maxUses,
                          final boolean experienceReward) {
        this(result, uses, maxUses, experienceReward, 0, 0.0f);
    }

    public MerchantRecipe(final ItemStack result, final int uses, final int maxUses,
                          final boolean experienceReward, final int villagerExperience,
                          final float priceMultiplier) {
        this(result, uses, maxUses, experienceReward, villagerExperience, priceMultiplier, 0, 0);
    }

    public MerchantRecipe(final ItemStack result, final int uses, final int maxUses,
                          final boolean experienceReward, final int villagerExperience,
                          final float priceMultiplier, final int demand, final int specialPrice) {
        this(result, uses, maxUses, experienceReward, villagerExperience, priceMultiplier,
                demand, specialPrice, false);
    }

    public MerchantRecipe(final ItemStack result, final int uses, final int maxUses,
                          final boolean experienceReward, final int villagerExperience,
                          final float priceMultiplier, final boolean ignoreDiscounts) {
        this(result, uses, maxUses, experienceReward, villagerExperience, priceMultiplier,
                0, 0, ignoreDiscounts);
    }

    public MerchantRecipe(final ItemStack result, final int uses, final int maxUses,
                          final boolean experienceReward, final int villagerExperience,
                          final float priceMultiplier, final int demand, final int specialPrice,
                          final boolean ignoreDiscounts) {
        Preconditions.checkArgument(!result.isEmpty(), "Recipe cannot have an empty result.");
        this.ignoreDiscounts = ignoreDiscounts;
        this.result = result;
        this.uses = uses;
        this.maxUses = maxUses;
        this.experienceReward = experienceReward;
        this.villagerExperience = villagerExperience;
        this.priceMultiplier = priceMultiplier;
        this.demand = demand;
        this.specialPrice = specialPrice;
    }

    @Override
    public ItemStack getResult() {
        return result.clone();
    }

    public void addIngredient(final ItemStack item) {
        Preconditions.checkState(ingredients.size() < 2,
                "MerchantRecipe can only have maximum 2 ingredients");
        Preconditions.checkArgument(!item.isEmpty(),
                "Recipe cannot have an empty itemstack ingredient.");
        ingredients.add(item.clone());
    }

    public void removeIngredient(final int index) {
        ingredients.remove(index);
    }

    public void setIngredients(final List<ItemStack> ingredients) {
        Preconditions.checkState(ingredients.size() <= 2,
                "MerchantRecipe can only have maximum 2 ingredients");
        this.ingredients = new ArrayList<>();
        for (final ItemStack item : ingredients) {
            Preconditions.checkArgument(!item.isEmpty(),
                    "Recipe cannot have an empty itemstack ingredient.");
            this.ingredients.add(item.clone());
        }
    }

    public List<ItemStack> getIngredients() {
        final List<ItemStack> copy = new ArrayList<>();
        for (final ItemStack item : ingredients) {
            copy.add(item.clone());
        }
        return copy;
    }

    /** 第一原料的"调整后"副本（真实价格公式，不修改内部存储）。 */
    public ItemStack getAdjustedIngredient1() {
        if (ingredients.isEmpty()) {
            return null;
        }
        final ItemStack first = ingredients.get(0).clone();
        adjust(first);
        return first;
    }

    /**
     * 就地调整原料数量：{@code max(1, min(maxStackSize, amount + floor(amount*demand*priceMultiplier) + specialPrice))}。
     * 空/AIR/非正数量直接返回（不调整）。
     */
    public void adjust(final ItemStack item) {
        if (item == null || item.getType() == Material.AIR || item.getAmount() <= 0) {
            return;
        }
        final int amount = item.getAmount();
        final int adjustment = Math.max(0,
                NumberConversions.floor((double) ((float) amount * getDemand() * getPriceMultiplier())));
        item.setAmount(Math.max(1, Math.min(item.getMaxStackSize(),
                amount + adjustment + getSpecialPrice())));
    }

    public int getDemand() {
        return demand;
    }

    public void setDemand(final int demand) {
        this.demand = demand;
    }

    public int getSpecialPrice() {
        return specialPrice;
    }

    public void setSpecialPrice(final int specialPrice) {
        this.specialPrice = specialPrice;
    }

    public int getUses() {
        return uses;
    }

    public void setUses(final int uses) {
        this.uses = uses;
    }

    public int getMaxUses() {
        return maxUses;
    }

    public void setMaxUses(final int maxUses) {
        this.maxUses = maxUses;
    }

    public boolean hasExperienceReward() {
        return experienceReward;
    }

    public void setExperienceReward(final boolean experienceReward) {
        this.experienceReward = experienceReward;
    }

    public int getVillagerExperience() {
        return villagerExperience;
    }

    public void setVillagerExperience(final int villagerExperience) {
        this.villagerExperience = villagerExperience;
    }

    public float getPriceMultiplier() {
        return priceMultiplier;
    }

    public void setPriceMultiplier(final float priceMultiplier) {
        this.priceMultiplier = priceMultiplier;
    }

    public boolean shouldIgnoreDiscounts() {
        return ignoreDiscounts;
    }

    public void setIgnoreDiscounts(final boolean ignoreDiscounts) {
        this.ignoreDiscounts = ignoreDiscounts;
    }
}
