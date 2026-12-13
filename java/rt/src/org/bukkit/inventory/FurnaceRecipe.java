package org.bukkit.inventory;

import java.util.Objects;

import org.bukkit.Material;

import com.mcchajian.rt.recipe.KeyedRecipe;

/**
 * 熔炉（smelting）配方 —— <b>手写最小实现</b>，数据来自 C++ datapack 解析器。
 *
 * <p>真实实现：输入选择器、产物、经验值、烧炼时间。
 *
 * <p><b>经验/时间的数据来源说明（不伪造）</b>：datapack 的
 * {@code minecraft:smelting} JSON 本身不含 {@code experience}/{@code cookingtime}
 * 字段（原版对数据包 smelting 配方使用固定默认值 200 tick / 0.0 经验，随后由
 * 服务端按配方类型套用）。C++ 解析器同样只给出 {@code ingredient}/{@code result}，
 * 因此这里采用<b>原版数据包默认值</b>（{@code cookingTime=200}、{@code experience=0.0f}），
 * 并允许调用方显式覆盖；这不是从 JSON 编造出来的值。
 *
 * <p>本类已登记 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public class FurnaceRecipe implements Recipe, KeyedRecipe, org.bukkit.Keyed {

    /** 原版数据包 smelting 配方的默认烧炼时间（tick）。 */
    public static final int DEFAULT_COOKING_TIME = 200;
    /** 原版数据包 smelting 配方的默认经验值。 */
    public static final float DEFAULT_EXPERIENCE = 0.0f;

    private final String id;
    private final ItemStack result;
    private RecipeChoice input;
    private float experience = DEFAULT_EXPERIENCE;
    private int cookingTime = DEFAULT_COOKING_TIME;

    /**
     * 以真实配方 id（{@code "ns:path"}）构造。
     *
     * @param namespacedId 配方 id（非空）
     * @param result       产物（非空、非 AIR）
     * @param input        输入选择器（非 null）
     */
    public FurnaceRecipe(final String namespacedId, final ItemStack result,
                         final RecipeChoice input) {
        if (namespacedId == null || namespacedId.isEmpty()) {
            throw new IllegalArgumentException("namespacedId cannot be null/empty");
        }
        if (result == null || result.getType() == null || result.isEmpty()) {
            throw new IllegalArgumentException("result cannot be null/empty");
        }
        Objects.requireNonNull(input, "input");
        this.id = namespacedId;
        this.result = result;
        this.input = input.clone();
    }

    /**
     * 以真实配方 id + {@link Material} 输入构造。
     *
     * @param namespacedId 配方 id
     * @param result       产物
     * @param input        输入材料
     */
    public FurnaceRecipe(final String namespacedId, final ItemStack result,
                         final Material input) {
        this(namespacedId, result, new RecipeChoice.MaterialChoice(input));
    }

    /**
     * 上游签名：以 {@link org.bukkit.NamespacedKey} + 产物 + 输入材料构造（键真实可用）。
     *
     * @param key          配方键（非 null）
     * @param result       产物（非空、非 AIR）
     * @param input        输入材料（非 null）
     * @param experience   经验值（&gt;= 0）
     * @param cookingTime  烧炼时间（&gt; 0）
     */
    public FurnaceRecipe(final org.bukkit.NamespacedKey key, final ItemStack result,
                         final Material input, final float experience, final int cookingTime) {
        this(requireKey(key), result, input);
        setExperience(experience);
        setCookingTime(cookingTime);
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
    public FurnaceRecipe() {
        throw new UnsupportedOperationException(
                "not implemented: FurnaceRecipe()"
                        + "（缺键/产物；请用 FurnaceRecipe(String, ItemStack, RecipeChoice)"
                        + " 或 FurnaceRecipe(NamespacedKey, ItemStack, Material, float, int)）");
    }

    /** 设置输入选择器。 */
    public FurnaceRecipe setInputChoice(final RecipeChoice choice) {
        Objects.requireNonNull(choice, "choice");
        this.input = choice.clone();
        return this;
    }

    /** 设置输入材料。 */
    public FurnaceRecipe setInput(final Material material) {
        return setInputChoice(new RecipeChoice.MaterialChoice(material));
    }

    /** 输入选择器（只读副本）。 */
    public RecipeChoice getInputChoice() {
        return input.clone();
    }

    /**
     * 输入代表物品。
     *
     * @throws UnsupportedOperationException 输入是标签/未知物品
     */
    public ItemStack getInput() {
        return input.getItemStack();
    }

    /** 经验值（原版数据包默认 0.0）。 */
    public float getExperience() {
        return experience;
    }

    /** 设置经验值（非负）。 */
    public void setExperience(final float experience) {
        if (experience < 0.0f) {
            throw new IllegalArgumentException("experience must be >= 0");
        }
        this.experience = experience;
    }

    /** 烧炼时间（tick；原版数据包默认 200）。 */
    public int getCookingTime() {
        return cookingTime;
    }

    /** 设置烧炼时间（正数）。 */
    public void setCookingTime(final int cookingTime) {
        if (cookingTime <= 0) {
            throw new IllegalArgumentException("cookingTime must be > 0");
        }
        this.cookingTime = cookingTime;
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
        return "FurnaceRecipe{" + id + " " + input + " -> " + result.getType()
                + "x" + result.getAmount() + " time=" + cookingTime + "t exp=" + experience + "}";
    }
}
