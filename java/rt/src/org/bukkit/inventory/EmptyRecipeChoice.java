// ============================================================================
//  org.bukkit.inventory.EmptyRecipeChoice —— 手写真实实现（skip-runtime 白名单）
//
//  paper-api 的包内 record（配方原料"空"选择器）；实现逐方法对照字节码。
// ============================================================================
package org.bukkit.inventory;

import java.util.Objects;

/**
 * 空的配方原料选择器——<b>真实实现</b>（生成壳 7 个方法全部 UOE）。
 *
 * <p>语义（与 paper-api 一致）：{@link #test(ItemStack)} 恒 false；
 * {@link #getItemStack()} 明确 UOE；{@link #validate(boolean)} 只在允许空时通过；
 * {@link #clone()} 返回自身（无状态不可变）。
 */
record EmptyRecipeChoice() implements RecipeChoice {

    static final RecipeChoice INSTANCE = new EmptyRecipeChoice();

    @Override
    public ItemStack getItemStack() {
        throw new UnsupportedOperationException("This is an empty RecipeChoice");
    }

    @Override
    public RecipeChoice clone() {
        return this;
    }

    @Override
    public boolean test(final ItemStack itemStack) {
        return false;
    }

    /** 语义上确实"空"（与本运行时 RecipeChoice 便利方法一致）。 */
    @Override
    public boolean isEmpty() {
        return true;
    }

    @Override
    public RecipeChoice validate(final boolean allowEmpty) {
        if (allowEmpty) {
            return this;
        }
        throw new IllegalArgumentException("empty RecipeChoice isn't allowed here");
    }

    @Override
    public boolean equals(final Object obj) {
        return obj instanceof EmptyRecipeChoice;
    }

    @Override
    public int hashCode() {
        return Objects.hash();
    }

    @Override
    public String toString() {
        return "EmptyRecipeChoice[]";
    }
}
