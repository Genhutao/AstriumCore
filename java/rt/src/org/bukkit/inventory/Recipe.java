package org.bukkit.inventory;

/**
 * 配方（Bukkit {@code Recipe} 的<b>手写最小接口</b>，取代生成器的 athrow 壳）。
 *
 * <p>上游 Paper 的 {@code Recipe} 还继承 {@code Keyed}（{@code getKey()}）。本运行时的手写
 * 配方实现类（{@code ShapedRecipe}/{@code ShapelessRecipe}/{@code FurnaceRecipe}）同时实现
 * {@link org.bukkit.Keyed}（{@link org.bukkit.NamespacedKey} 已是手写真实实现），但本接口
 * 自身保持与生成壳一致的<b>最小形状</b>（仅 {@link #getResult()}），以保证生成物中已实现
 * 该接口的类型二进制兼容。配方键另经 {@code com.mcchajian.rt.recipe.KeyedRecipe}
 * 以字符串形式提供（{@code ns:path}）。
 *
 * <p>数据来源：C++ datapack 解析器（{@code native/src/datapack/recipe*.cpp}）。
 * 本接口不伪造任何配方——运行期没有加载 datapack 时，{@code Server#getRecipesFor}
 * 返回空表而不是编造配方。
 *
 * <p>本类已登记 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public interface Recipe {

    /**
     * 配方产物（真实解析出的 {@code result}；数量已按 datapack 的 {@code count} 写入）。
     *
     * @return 产物物品堆
     */
    ItemStack getResult();
}
