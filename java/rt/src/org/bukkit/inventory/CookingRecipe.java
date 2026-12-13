// ============================================================================
//  org.bukkit.inventory.CookingRecipe —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（2 构造器 + 15 方法，泛型自类型返回）；
//  实现逐方法对照 paper-api 字节码（输入选择器 validate+clone、经验/时间/分组/分类）。
// ============================================================================
package org.bukkit.inventory;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.recipe.CookingBookCategory;

/**
 * 烧炼类配方（熔炉/烟熏炉/高炉的公共基类）——<b>真实实现</b>（生成壳 15 个方法全部 UOE）。
 *
 * <p>纯字段语义：key / 产物副本 / 原料选择器 / 经验 / 烧炼时间 / 分组 / 分类
 * （默认 {@link CookingBookCategory#MISC}）。自类型返回（{@code T setInputChoice}）
 * 供子类链式调用。
 */
public abstract class CookingRecipe<T extends CookingRecipe> implements Recipe, org.bukkit.Keyed {

    private final NamespacedKey key;
    private final ItemStack output;
    private RecipeChoice ingredient;
    private float experience;
    private int cookingTime;
    private String group = "";
    private CookingBookCategory category = CookingBookCategory.MISC;

    public CookingRecipe(final NamespacedKey key, final ItemStack result, final Material input,
                         final float experience, final int cookingTime) {
        this(key, result, new RecipeChoice.MaterialChoice(input), experience, cookingTime);
    }

    public CookingRecipe(final NamespacedKey key, final ItemStack result,
                         final RecipeChoice input, final float experience,
                         final int cookingTime) {
        com.google.common.base.Preconditions.checkArgument(!result.isEmpty(),
                "Recipe cannot have an empty result.");
        this.key = key;
        this.output = new ItemStack(result);
        this.ingredient = input.validate(false).clone();
        this.experience = experience;
        this.cookingTime = cookingTime;
    }

    public CookingRecipe setInput(final Material material) {
        return setInputChoice(new RecipeChoice.MaterialChoice(material));
    }

    public ItemStack getInput() {
        return ingredient.getItemStack();
    }

    @SuppressWarnings("unchecked")
    public T setInputChoice(final RecipeChoice input) {
        this.ingredient = input.validate(false).clone();
        return (T) this;
    }

    public RecipeChoice getInputChoice() {
        return ingredient.clone();
    }

    @Override
    public ItemStack getResult() {
        return new ItemStack(output);
    }

    public void setExperience(final float experience) {
        this.experience = experience;
    }

    public float getExperience() {
        return experience;
    }

    public void setCookingTime(final int cookingTime) {
        this.cookingTime = cookingTime;
    }

    public int getCookingTime() {
        return cookingTime;
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    public String getGroup() {
        return group;
    }

    public void setGroup(final String group) {
        this.group = group;
    }

    public CookingBookCategory getCategory() {
        return category;
    }

    public void setCategory(final CookingBookCategory category) {
        this.category = category;
    }
}
