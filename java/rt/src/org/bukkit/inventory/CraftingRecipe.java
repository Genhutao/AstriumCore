// ============================================================================
//  org.bukkit.inventory.CraftingRecipe —— 手写真实实现（skip-runtime 白名单）
//
//  公开/受保护签名与 paper-api 完全一致；实现逐方法对照 paper-api 字节码
//  （key/产物/分组/分类的纯字段语义 + checkResult 空产物校验）。
// ============================================================================
package org.bukkit.inventory;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.recipe.CraftingBookCategory;

/**
 * 有序/无序合成配方的公共基类——<b>真实实现</b>（生成壳 7 个方法全部 UOE）。
 *
 * <p>纯字段语义：key / 产物副本 / group / category；产物在构造与读取时均防
 * 外部修改（构造 copy、读取 clone，与 paper-api 一致）。
 */
public abstract class CraftingRecipe implements Recipe, org.bukkit.Keyed {

    private final NamespacedKey key;
    private final ItemStack output;
    private String group = "";
    private CraftingBookCategory category = CraftingBookCategory.MISC;

    protected CraftingRecipe(final NamespacedKey key, final ItemStack result) {
        com.google.common.base.Preconditions.checkArgument(key != null, "key cannot be null");
        this.key = key;
        this.output = new ItemStack(result);
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    @Override
    public ItemStack getResult() {
        return new ItemStack(output);
    }

    public String getGroup() {
        return group;
    }

    public void setGroup(final String group) {
        this.group = group;
    }

    public CraftingBookCategory getCategory() {
        return category;
    }

    public void setCategory(final CraftingBookCategory category) {
        this.category = category;
    }

    protected static ItemStack checkResult(final ItemStack result) {
        com.google.common.base.Preconditions.checkArgument(!result.isEmpty(),
                "Recipe cannot have an empty result.");
        return result;
    }
}
