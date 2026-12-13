package org.bukkit.inventory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.bukkit.Material;

import com.mcchajian.rt.recipe.KeyedRecipe;

/**
 * 有序（shaped）合成配方 —— <b>手写最小实现</b>，数据来自 C++ datapack 解析器。
 *
 * <p>支持范围（真实实现）：
 * <ul>
 *   <li>{@code shape} 1–3 行、每行等长 1–3 字符（与 Bukkit 约束一致）；</li>
 *   <li>{@code setIngredient(char, RecipeChoice/Material/ItemStack)}；</li>
 *   <li>{@link #getShape()} / {@link #getChoiceMap()} / {@link #getResult()}。</li>
 * </ul>
 *
 * <p><b>诚实边界</b>：
 * <ul>
 *   <li>{@link #ShapedRecipe()} 无参构造器抛 {@link UnsupportedOperationException}——
 *       没有键/产物时不可能成为可注册配方；请用
 *       {@link #ShapedRecipe(String, ItemStack)} 或
 *       {@link #ShapedRecipe(org.bukkit.NamespacedKey, ItemStack)}；</li>
 *   <li>{@link #getIngredientMap()} 对标签/未知物品原料会抛 UOE，而不是把标签猜成一个物品。</li>
 * </ul>
 *
 * <p>本类已登记 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public class ShapedRecipe implements Recipe, KeyedRecipe, org.bukkit.Keyed {

    private final String id;
    private final ItemStack result;
    private String[] shape = {"a"};
    private final Map<Character, RecipeChoice> choices = new LinkedHashMap<>();

    /**
     * 以真实配方 id（{@code "ns:path"}）构造。
     *
     * @param namespacedId 配方 id（非空）
     * @param result       产物（非空、非 AIR）
     */
    public ShapedRecipe(final String namespacedId, final ItemStack result) {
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
    public ShapedRecipe(final org.bukkit.NamespacedKey key, final ItemStack result) {
        this(requireKey(key), result);
    }

    private static String requireKey(final org.bukkit.NamespacedKey key) {
        if (key == null) {
            throw new IllegalArgumentException("key cannot be null");
        }
        return key.toString();
    }

    /**
     * 上游无参构造壳：没有 id/产物，无法成为可注册配方，明确抛 UOE。
     *
     * @throws UnsupportedOperationException 恒抛
     */
    public ShapedRecipe() {
        throw new UnsupportedOperationException(
                "not implemented: ShapedRecipe()"
                        + "（缺键/产物；请用 ShapedRecipe(String, ItemStack)"
                        + " 或 ShapedRecipe(NamespacedKey, ItemStack)）");
    }

    /**
     * 设置形状（1–3 行，每行等长 1–3），与 Bukkit 约束一致。
     *
     * @param rows 形状行（非空）
     * @return 自身（链式）
     * @throws IllegalArgumentException 行数/列数越界或行长不等
     */
    public ShapedRecipe shape(final String... rows) {
        if (rows == null || rows.length < 1 || rows.length > 3) {
            throw new IllegalArgumentException("shape 需要 1–3 行，收到: "
                    + (rows == null ? "null" : rows.length));
        }
        final int width = rows[0] == null ? 0 : rows[0].length();
        if (width < 1 || width > 3) {
            throw new IllegalArgumentException("shape 每行长度需 1–3，收到: " + width);
        }
        for (final String row : rows) {
            if (row == null || row.length() != width) {
                throw new IllegalArgumentException("shape 所有行必须等长: " + java.util.Arrays.toString(rows));
            }
        }
        this.shape = rows.clone();
        return this;
    }

    /**
     * 设置某符号的原料选择器。
     *
     * @param key    形状中的符号（不能是空格）
     * @param choice 原料选择器（非 null）
     * @return 自身（链式）
     */
    public ShapedRecipe setIngredient(final char key, final RecipeChoice choice) {
        if (key == ' ') {
            throw new IllegalArgumentException("空格保留为空白格，不能作为原料符号");
        }
        Objects.requireNonNull(choice, "choice");
        choices.put(Character.valueOf(key), choice.clone());
        return this;
    }

    /** 以 {@link Material} 设置原料（等价于 {@code setIngredient(key, new MaterialChoice(m))}）。 */
    public ShapedRecipe setIngredient(final char key, final Material material) {
        return setIngredient(key, new RecipeChoice.MaterialChoice(material));
    }

    /** 以 {@link ItemStack} 设置原料（等价于 {@code setIngredient(key, new ExactChoice(stack))}）。 */
    public ShapedRecipe setIngredient(final char key, final ItemStack stack) {
        return setIngredient(key, new RecipeChoice.ExactChoice(stack));
    }

    /** 形状副本。 */
    public String[] getShape() {
        return shape.clone();
    }

    /** 符号 → 原料选择器（只读副本，保持设置顺序）。 */
    public Map<Character, RecipeChoice> getChoiceMap() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(choices));
    }

    /**
     * 符号 → 代表物品。
     *
     * @throws UnsupportedOperationException 存在标签/未知物品原料（无法映射为单一 ItemStack）
     */
    public Map<Character, ItemStack> getIngredientMap() {
        final Map<Character, ItemStack> map = new LinkedHashMap<>();
        for (final Map.Entry<Character, RecipeChoice> entry : choices.entrySet()) {
            map.put(entry.getKey(), entry.getValue().getItemStack());
        }
        return Collections.unmodifiableMap(map);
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
        return "ShapedRecipe{" + id + " " + java.util.Arrays.toString(shape)
                + " -> " + result.getType() + "x" + result.getAmount() + "}";
    }
}
