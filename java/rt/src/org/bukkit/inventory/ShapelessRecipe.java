package org.bukkit.inventory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import org.bukkit.Material;

import com.mcchajian.rt.recipe.KeyedRecipe;

/**
 * 无序（shapeless）合成配方 —— <b>手写最小实现</b>，数据来自 C++ datapack 解析器。
 *
 * <p>真实实现：原料列表的增删、{@link #getChoiceList()}、{@link #getResult()}、
 * {@link #getKey()}。诚实边界：无参构造器抛 UOE（没有键/产物）；{@link #getIngredientList()}
 * 对标签/未知物品原料抛 UOE（不把标签猜成物品）。
 *
 * <p>本类已登记 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public class ShapelessRecipe implements Recipe, KeyedRecipe, org.bukkit.Keyed {

    private final String id;
    private final ItemStack result;
    private final List<RecipeChoice> ingredients = new ArrayList<>();

    /**
     * 以真实配方 id（{@code "ns:path"}）构造。
     *
     * @param namespacedId 配方 id（非空）
     * @param result       产物（非空、非 AIR）
     */
    public ShapelessRecipe(final String namespacedId, final ItemStack result) {
        if (namespacedId == null || namespacedId.isEmpty()) {
            throw new IllegalArgumentException("namespacedId cannot be null/empty");
        }
        if (result == null || result.getType() == null || result.isEmpty()) {
            throw new IllegalArgumentException("result cannot be null/empty");
        }
        this.id = namespacedId;
        this.result = result;
    }

    /**
     * 上游签名：以 {@link org.bukkit.NamespacedKey} + 产物构造（键真实可用）。
     *
     * @param key    配方键（非 null）
     * @param result 产物（非空、非 AIR）
     */
    public ShapelessRecipe(final org.bukkit.NamespacedKey key, final ItemStack result) {
        this(requireKey(key), result);
    }

    private static String requireKey(final org.bukkit.NamespacedKey key) {
        if (key == null) {
            throw new IllegalArgumentException("key cannot be null");
        }
        return key.toString();
    }

    /**
     * 上游无参构造壳：没有 id/产物，无法注册，明确抛 UOE。
     *
     * @throws UnsupportedOperationException 恒抛
     */
    public ShapelessRecipe() {
        throw new UnsupportedOperationException(
                "not implemented: ShapelessRecipe()"
                        + "（缺键/产物；请用 ShapelessRecipe(String, ItemStack)"
                        + " 或 ShapelessRecipe(NamespacedKey, ItemStack)）");
    }

    /** 追加原料选择器。 */
    public ShapelessRecipe addIngredient(final RecipeChoice choice) {
        Objects.requireNonNull(choice, "choice");
        ingredients.add(choice.clone());
        return this;
    }

    /** 追加 {@link Material} 原料。 */
    public ShapelessRecipe addIngredient(final Material material) {
        return addIngredient(new RecipeChoice.MaterialChoice(material));
    }

    /** 追加 {@link ItemStack} 精确原料。 */
    public ShapelessRecipe addIngredient(final ItemStack stack) {
        return addIngredient(new RecipeChoice.ExactChoice(stack));
    }

    /** 移除第一个匹配的选择器（{@code equals} 语义；上游为按内容匹配）。 */
    public ShapelessRecipe removeIngredient(final RecipeChoice choice) {
        if (choice != null) {
            ingredients.remove(choice);
        }
        return this;
    }

    /** 移除第一个匹配的 {@link Material} 原料。 */
    public ShapelessRecipe removeIngredient(final Material material) {
        if (material != null) {
            ingredients.removeIf(choice -> choice instanceof RecipeChoice.MaterialChoice
                    && ((RecipeChoice.MaterialChoice) choice).getChoices().contains(material));
        }
        return this;
    }

    /** 移除第一个匹配的 {@link ItemStack} 精确原料。 */
    public ShapelessRecipe removeIngredient(final ItemStack stack) {
        if (stack != null) {
            ingredients.removeIf(choice -> choice instanceof RecipeChoice.ExactChoice
                    && ((RecipeChoice.ExactChoice) choice).test(stack));
        }
        return this;
    }

    /** 原料选择器列表（只读快照）。 */
    public List<RecipeChoice> getChoiceList() {
        return Collections.unmodifiableList(new ArrayList<>(ingredients));
    }

    /**
     * 原料代表物品列表。
     *
     * @throws UnsupportedOperationException 存在标签/未知物品原料
     */
    public List<ItemStack> getIngredientList() {
        final List<ItemStack> list = new ArrayList<>(ingredients.size());
        for (final RecipeChoice choice : ingredients) {
            list.add(choice.getItemStack());
        }
        return Collections.unmodifiableList(list);
    }

    @Override
    public ItemStack getResult() {
        return result;
    }

    @Override
    public String getId() {
        return id;
    }

    /** Bukkit {@code Keyed#getKey()}：由真实 id 构造键（{@code NamespacedKey} 手写实现）。 */
    @Override
    public org.bukkit.NamespacedKey getKey() {
        return org.bukkit.NamespacedKey.fromString(id);
    }

    @Override
    public net.kyori.adventure.key.Key key() {
        return getKey();
    }

    @Override
    public String toString() {
        return "ShapelessRecipe{" + id + " " + ingredients.size()
                + " ingredients -> " + result.getType() + "x" + result.getAmount() + "}";
    }
}
