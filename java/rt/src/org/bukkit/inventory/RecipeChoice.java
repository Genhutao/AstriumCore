package org.bukkit.inventory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

import org.bukkit.Material;

/**
 * 配方原料选择器（Bukkit {@code RecipeChoice} 的<b>手写最小实现</b>）。
 *
 * <p>提供插件最常用的两种（与上游同名同签名）：
 * <ul>
 *   <li>{@link MaterialChoice}：按 {@link Material} 集合匹配；</li>
 *   <li>{@link ExactChoice}：按 {@link ItemStack#isSimilar(ItemStack)} 精确匹配。</li>
 * </ul>
 * 另有两种<b>诚实型</b>选择器（上游没有，用于本运行时的数据边界）：
 * <ul>
 *   <li>{@link TagChoice}：datapack 原料是标签（{@code #ns:tag}）。C++ 目前只把标签
 *       原样保留、未解析 {@code data/<ns>/tags/} 内容，因此这里<b>不</b>编造候选物品；
 *       访问 {@link TagChoice#getItemStack()} / {@link TagChoice#test(ItemStack)} 会抛
 *       {@link UnsupportedOperationException} 并说明缺什么。</li>
 *   <li>{@link UnknownItemChoice}：物品 id 在 {@code Material} 注册表不存在（如模组物品）。
 *       同理不猜 Material，访问时明确抛 UOE。</li>
 * </ul>
 *
 * <p>本类已登记 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public interface RecipeChoice extends Predicate<ItemStack>, Cloneable {

    /**
     * 返回一个代表该选择的物品堆（上游语义：集合中任取一个）。
     *
     * @return 代表物品
     * @throws UnsupportedOperationException 该选择无法用单一 ItemStack 表示（标签/未知物品）
     */
    ItemStack getItemStack();

    /**
     * 深拷贝该选择器。
     *
     * <p>注意：{@link Cloneable} 的约定是 {@code Object#clone()}（protected），接口层面
     * 这里只是用一个同签名的公开方法表达"可克隆"，因此不加 {@code @Override}。
     *
     * @return 独立副本
     */
    RecipeChoice clone();

    @Override
    boolean test(ItemStack item);

    /**
     * 校验该选择是否可注册（上游签名）。
     *
     * @param allowEmpty 是否允许空集合
     * @return 自身
     * @throws IllegalArgumentException 集合为空且 {@code allowEmpty=false}
     */
    default RecipeChoice validate(final boolean allowEmpty) {
        if (!allowEmpty && isEmpty()) {
            throw new IllegalArgumentException("RecipeChoice 不能为空");
        }
        return this;
    }

    /** 该选择是否不含任何候选（诚实型选择器也视为非空：它代表一个真实数据节点）。 */
    default boolean isEmpty() {
        return false;
    }

    /**
     * 空的原料选择器单例（上游 {@code RecipeChoice.empty()} 同语义：任何物品都不匹配，
     * 允许作为「无附加材料」的占位）。
     *
     * @return 空选择器
     */
    static RecipeChoice empty() {
        return EmptyRecipeChoice.INSTANCE;
    }

    // ==================================================================
    //  MaterialChoice：按 Material 集合匹配
    // ==================================================================

    /** 按 {@link Material} 集合匹配（上游 {@code RecipeChoice.MaterialChoice}）。 */
    class MaterialChoice implements RecipeChoice {

        private final List<Material> choices;

        protected MaterialChoice() {
            choices = List.of();
        }

        public MaterialChoice(Material material) {
            this(Collections.singletonList(material));
        }

        public MaterialChoice(org.bukkit.Tag<Material> tag) {
            this(Objects.requireNonNull(tag, "tag").getValues());
        }

        public MaterialChoice(List<Material> choices) {
            this((Collection<Material>) choices);
        }

        /**
         * @param choices 候选材料（非空、不含 null）
         * @throws IllegalArgumentException 空 / 含 null
         */
        public MaterialChoice(final Material... choices) {
            Objects.requireNonNull(choices, "choices");
            this.choices = copyOf(Arrays.asList(choices));
        }

        /**
         * @param choices 候选材料集合（非空、不含 null）
         * @throws IllegalArgumentException 空 / 含 null
         */
        public MaterialChoice(final Collection<Material> choices) {
            Objects.requireNonNull(choices, "choices");
            this.choices = copyOf(choices);
        }

        private static List<Material> copyOf(final Collection<Material> source) {
            if (source.isEmpty()) {
                throw new IllegalArgumentException("MaterialChoice 需要至少一个 Material");
            }
            final List<Material> list = new ArrayList<>(source.size());
            for (final Material material : source) {
                if (material == null) {
                    throw new IllegalArgumentException("MaterialChoice 不能含 null Material");
                }
                list.add(material);
            }
            return Collections.unmodifiableList(list);
        }

        /** 候选材料（只读，保持传入顺序）。 */
        public List<Material> getChoices() {
            return choices;
        }

        @Override
        public boolean isEmpty() {
            return choices.isEmpty();
        }

        @Override
        public ItemStack getItemStack() {
            return new ItemStack(choices.get(0));
        }

        @Override
        public boolean test(final ItemStack item) {
            return item != null && choices.contains(item.getType());
        }

        @Override
        public int hashCode() {
            return choices.hashCode();
        }

        @Override
        public boolean equals(Object other) {
            return other == this || (other instanceof MaterialChoice that &&
                    getClass() == that.getClass() && choices.equals(that.choices));
        }

        @Override
        public MaterialChoice clone() {
            try {
                // The backing list and Material values are immutable.
                return (MaterialChoice) super.clone();
            } catch (CloneNotSupportedException impossible) {
                throw new AssertionError(impossible);
            }
        }

        @Override
        public String toString() {
            return "MaterialChoice" + choices;
        }
    }

    // ==================================================================
    //  ExactChoice：按 ItemStack 精确（isSimilar）匹配
    // ==================================================================

    /** 按 {@link ItemStack#isSimilar(ItemStack)} 精确匹配（上游 {@code RecipeChoice.ExactChoice}）。 */
    final class ExactChoice implements RecipeChoice {

        private final List<ItemStack> choices;

        public ExactChoice(ItemStack item) {
            this(Collections.singletonList(item));
        }

        public ExactChoice(List<ItemStack> choices) {
            this((Collection<ItemStack>) choices);
        }

        /**
         * @param choices 候选物品（非空、不含 null/AIR）
         * @throws IllegalArgumentException 空 / 含 null / 含空物品
         */
        public ExactChoice(final ItemStack... choices) {
            Objects.requireNonNull(choices, "choices");
            this.choices = copyOf(Arrays.asList(choices));
        }

        /**
         * @param choices 候选物品集合（非空、不含 null/AIR）
         * @throws IllegalArgumentException 空 / 含 null / 含空物品
         */
        public ExactChoice(final Collection<ItemStack> choices) {
            Objects.requireNonNull(choices, "choices");
            this.choices = copyOf(choices);
        }

        private static List<ItemStack> copyOf(final Collection<ItemStack> source) {
            if (source.isEmpty()) {
                throw new IllegalArgumentException("ExactChoice 需要至少一个 ItemStack");
            }
            final List<ItemStack> list = new ArrayList<>(source.size());
            for (final ItemStack stack : source) {
                if (stack == null) {
                    throw new IllegalArgumentException("ExactChoice 不能含 null ItemStack");
                }
                if (stack.isEmpty()) {
                    throw new IllegalArgumentException("ExactChoice 不能含空物品（AIR x0）");
                }
                list.add(stack.clone());
            }
            return Collections.unmodifiableList(list);
        }

        /** 候选物品（只读副本）。 */
        public List<ItemStack> getChoices() {
            return copyOf(choices);
        }

        @Override
        public ItemStack getItemStack() {
            return choices.get(0).clone();
        }

        @Override
        public boolean test(final ItemStack item) {
            if (item == null) {
                return false;
            }
            for (final ItemStack choice : choices) {
                if (choice.isSimilar(item)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public int hashCode() {
            return choices.hashCode();
        }

        @Override
        public boolean equals(Object other) {
            return other == this || (other instanceof ExactChoice that &&
                    getClass() == that.getClass() && choices.equals(that.choices));
        }

        @Override
        public ExactChoice clone() {
            return new ExactChoice(choices);
        }

        @Override
        public String toString() {
            final StringBuilder sb = new StringBuilder("ExactChoice[");
            for (int i = 0; i < choices.size(); ++i) {
                if (i != 0) {
                    sb.append(',');
                }
                final ItemStack stack = choices.get(i);
                sb.append(stack.getType()).append('x').append(stack.getAmount());
            }
            return sb.append(']').toString();
        }
    }

    // ==================================================================
    //  TagChoice：标签原料（数据未解析，不伪造候选）
    // ==================================================================

    /**
     * 标签型原料（{@code #ns:tag}）。
     *
     * <p>C++ 解析器目前只保留原始标签串（{@code recipe.h} 的 {@code "#ns:tag"} 语义），
     * 未解析 {@code data/<ns>/tags/item/**.json}，因此本类<b>不</b>把标签猜成任何物品：
     * {@link #getItemStack()} 与 {@link #test(ItemStack)} 都抛 UOE 说明缺什么。
     */
    final class TagChoice implements RecipeChoice {

        private final String tag;

        /**
         * @param tag 带 {@code #} 前缀的标签串，如 {@code #minecraft:coals}
         * @throws IllegalArgumentException tag 为 null / 空 / 不以 '#' 开头
         */
        public TagChoice(final String tag) {
            if (tag == null || tag.isEmpty() || tag.charAt(0) != '#') {
                throw new IllegalArgumentException(
                        "TagChoice 需要 '#ns:tag' 形式，收到: " + tag);
            }
            this.tag = tag;
        }

        /** 原始标签串（含 '#'）。 */
        public String getTag() {
            return tag;
        }

        @Override
        public ItemStack getItemStack() {
            throw new UnsupportedOperationException(
                    "not implemented: RecipeChoice.TagChoice.getItemStack(" + tag + ")"
                            + "（C++ 未解析 tags/item 标签表，不伪造候选物品）");
        }

        @Override
        public boolean test(final ItemStack item) {
            throw new UnsupportedOperationException(
                    "not implemented: RecipeChoice.TagChoice.test(" + tag + ")"
                            + "（C++ 未解析 tags/item 标签表，不伪造候选物品）");
        }

        @Override
        public TagChoice clone() {
            return new TagChoice(tag);
        }

        @Override
        public String toString() {
            return "TagChoice[" + tag + "]";
        }
    }

    // ==================================================================
    //  UnknownItemChoice：Material 注册表里没有的物品 id（不伪造 Material）
    // ==================================================================

    /** 无法映射到 {@link Material} 的物品 id（如模组物品）。 */
    final class UnknownItemChoice implements RecipeChoice {

        private final String itemId;

        /**
         * @param itemId 物品 id，如 {@code modid:thing}
         */
        public UnknownItemChoice(final String itemId) {
            if (itemId == null || itemId.isEmpty()) {
                throw new IllegalArgumentException("UnknownItemChoice 需要物品 id");
            }
            this.itemId = itemId;
        }

        /** 原始物品 id。 */
        public String getItemId() {
            return itemId;
        }

        @Override
        public ItemStack getItemStack() {
            throw new UnsupportedOperationException(
                    "not implemented: RecipeChoice.UnknownItemChoice.getItemStack(" + itemId + ")"
                            + "（Material 注册表无此物品 id，不伪造 Material）");
        }

        @Override
        public boolean test(final ItemStack item) {
            throw new UnsupportedOperationException(
                    "not implemented: RecipeChoice.UnknownItemChoice.test(" + itemId + ")"
                            + "（Material 注册表无此物品 id，不伪造 Material）");
        }

        @Override
        public UnknownItemChoice clone() {
            return new UnknownItemChoice(itemId);
        }

        @Override
        public String toString() {
            return "UnknownItemChoice[" + itemId + "]";
        }
    }
}
