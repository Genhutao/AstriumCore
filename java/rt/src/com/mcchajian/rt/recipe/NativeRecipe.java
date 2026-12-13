package com.mcchajian.rt.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;

/**
 * 非「形状/无序/熔炉/切石」类型的<b>真实数据承载配方</b>。
 *
 * <p>上游 Bukkit 为 blasting / smoking / campfire_cooking / smithing_transform /
 * smithing_trim / crafting_transmute / crafting_special_* 提供了各自的类，但本运行时
 * 的手写 Bukkit 类只覆盖 ShapedRecipe / ShapelessRecipe / FurnaceRecipe /
 * StonecuttingRecipe。为避免把这些配方<b>丢弃或改型伪造</b>，本类原样保存：
 * <ul>
 *   <li>{@code id}：C++ 扁平表里的真实配方 id（{@code ns:path}）；</li>
 *   <li>{@code type}：官方 JSON 的原始 {@code type}（如 {@code minecraft:smithing_transform}）；</li>
 *   <li>{@code result}：真实产物；官方 JSON 本身无 result 的类型
 *       （{@code smithing_trim} / {@code crafting_special_*}）为 AIR（{@link #hasResult()} = false）；</li>
 *   <li>{@code ingredients}：真实原料选择器（标签保留为 {@link RecipeChoice.TagChoice}，
 *       未知物品保留为 {@link RecipeChoice.UnknownItemChoice}，不猜 Material）。</li>
 * </ul>
 *
 * <p>线程安全：构造后不可变；{@link #getResult()} / {@link #getIngredients()} 返回拷贝，
 * 调用方修改不影响注册表。
 */
public final class NativeRecipe implements Recipe, KeyedRecipe, org.bukkit.Keyed {

    private final String id;
    private final String type;
    private final ItemStack result;
    private final List<RecipeChoice> ingredients;
    private final boolean hasResult;

    /**
     * @param id         真实配方 id（{@code ns:path}，非空）
     * @param type       原始 type（如 {@code minecraft:smoking}，非空）
     * @param result     产物；官方无 result 的类型传 {@code new ItemStack(Material.AIR)}
     * @param ingredients 原料选择器（可空列表）
     * @param hasResult  官方 JSON 是否声明了 result
     */
    public NativeRecipe(final String id, final String type, final ItemStack result,
                        final List<RecipeChoice> ingredients, final boolean hasResult) {
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("id cannot be null/empty");
        }
        if (type == null || type.isEmpty()) {
            throw new IllegalArgumentException("type cannot be null/empty");
        }
        if (result == null) {
            throw new IllegalArgumentException("result cannot be null（无产物类型请传 AIR）");
        }
        this.id = id;
        this.type = type;
        this.result = new ItemStack(result);
        final List<RecipeChoice> copy = new ArrayList<>();
        if (ingredients != null) {
            for (final RecipeChoice choice : ingredients) {
                if (choice != null) {
                    copy.add(choice.clone());
                }
            }
        }
        this.ingredients = Collections.unmodifiableList(copy);
        this.hasResult = hasResult;
    }

    @Override
    public String getId() {
        return id;
    }

    /** 官方 JSON 的原始 type（诊断/区分 blasting / smoking / smithing 等用）。 */
    public String getType() {
        return type;
    }

    /** 官方 JSON 是否声明了 result（{@code smithing_trim} / {@code crafting_special_*} 为 false）。 */
    public boolean hasResult() {
        return hasResult;
    }

    /** 真实原料选择器快照（按 C++ 表槽位顺序；空槽已跳过）。 */
    public List<RecipeChoice> getIngredients() {
        final List<RecipeChoice> copy = new ArrayList<>();
        for (final RecipeChoice choice : ingredients) {
            copy.add(choice.clone());
        }
        return copy;
    }

    @Override
    public ItemStack getResult() {
        return new ItemStack(result);
    }

    @Override
    public NamespacedKey getKey() {
        return NamespacedKey.fromString(id);
    }

    @Override
    public String toString() {
        return "NativeRecipe[" + id + " type=" + type + " result="
                + (hasResult ? result.getType() + " x" + result.getAmount() : "<none>")
                + " ingredients=" + ingredients.size() + "]";
    }

    /** 无 result 类型的规范空产物（AIR，{@link ItemStack#isEmpty()} 为 true）。 */
    public static ItemStack emptyResult() {
        return new ItemStack(Material.AIR);
    }
}
