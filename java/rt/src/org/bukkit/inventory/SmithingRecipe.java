// ============================================================================
//  org.bukkit.inventory.SmithingRecipe —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（2 构造器 + 6 方法）；实现逐方法对照 paper-api 字节码
//  （模板/基底/附加选择器 + 是否复制数据组件）。
// ============================================================================
package org.bukkit.inventory;

import org.bukkit.NamespacedKey;

/**
 * 锻造台配方——<b>真实实现</b>（生成壳 6 个方法全部 UOE）。
 *
 * <p>纯字段语义：key / 产物 / {@code base}（基底选择器）/ {@code addition}（附加材料）/
 * {@code copyDataComponents}。选择器在构造时 validate(true)+clone（允许空 = 上游语义）。
 */
public class SmithingRecipe implements Recipe, org.bukkit.Keyed {

    private final NamespacedKey key;
    private final ItemStack result;
    private final RecipeChoice base;
    private final RecipeChoice addition;
    private final boolean copyDataComponents;

    public SmithingRecipe(final NamespacedKey key, final ItemStack result,
                          final RecipeChoice base, final RecipeChoice addition) {
        this(key, result, base, addition, true);
    }

    public SmithingRecipe(final NamespacedKey key, final ItemStack result,
                          final RecipeChoice base, final RecipeChoice addition,
                          final boolean copyDataComponents) {
        com.google.common.base.Preconditions.checkArgument(!result.isEmpty(),
                "Recipe cannot have an empty result.");
        this.copyDataComponents = copyDataComponents;
        this.key = key;
        this.result = result;
        this.base = base == null
                ? RecipeChoice.empty()
                : base.validate(true).clone();
        this.addition = addition == null
                ? RecipeChoice.empty()
                : addition.validate(true).clone();
    }

    public RecipeChoice getBase() {
        return base.clone();
    }

    public RecipeChoice getAddition() {
        return addition.clone();
    }

    @Override
    public ItemStack getResult() {
        return result.clone();
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    public boolean willCopyNbt() {
        return copyDataComponents;
    }

    public boolean willCopyDataComponents() {
        return copyDataComponents;
    }
}
