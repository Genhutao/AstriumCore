// ============================================================================
//  org.bukkit.inventory.StonecuttingRecipe —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（2 构造器 + 9 方法）；实现逐方法对照 paper-api 字节码。
// ============================================================================
package org.bukkit.inventory;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;

/**
 * 切石机配方——<b>真实实现</b>（生成壳 9 个方法全部 UOE）。
 *
 * <p>纯字段语义：key / 产物副本 / 原料选择器（validate(false) + clone）/ group。
 */
public class StonecuttingRecipe implements Recipe, org.bukkit.Keyed {

    private final NamespacedKey key;
    private final ItemStack output;
    private RecipeChoice ingredient;
    private String group = "";

    public StonecuttingRecipe(final NamespacedKey key, final ItemStack result,
                              final Material input) {
        this(key, result, new RecipeChoice.MaterialChoice(input));
    }

    public StonecuttingRecipe(final NamespacedKey key, final ItemStack result,
                              final RecipeChoice input) {
        com.google.common.base.Preconditions.checkArgument(!result.isEmpty(),
                "Recipe cannot have an empty result.");
        this.key = key;
        this.output = new ItemStack(result);
        this.ingredient = input.validate(false).clone();
    }

    public StonecuttingRecipe setInput(final Material material) {
        return setInputChoice(new RecipeChoice.MaterialChoice(material));
    }

    public ItemStack getInput() {
        return ingredient.getItemStack();
    }

    public StonecuttingRecipe setInputChoice(final RecipeChoice input) {
        this.ingredient = input.validate(false).clone();
        return this;
    }

    public RecipeChoice getInputChoice() {
        return ingredient.clone();
    }

    @Override
    public ItemStack getResult() {
        return new ItemStack(output);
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
}
