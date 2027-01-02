package org.bukkit.inventory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;

import com.mcchajian.rt.inventory.ItemComponentCodec;
import com.mcchajian.rt.inventory.ItemComponentDefaults;
import com.mcchajian.rt.inventory.ItemMetaImpl;
import com.mcchajian.rt.inventory.ItemStackBytes;
import com.mcchajian.rt.inventory.PdcView;

import io.papermc.paper.datacomponent.DataComponentBuilder;
import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;

/**
 * 物品堆（真实实现，取代生成器的 {@code ItemStack} 壳）。
 *
 * <p><b>已真实实现</b>：
 * <ul>
 *   <li>构造器（{@link Material} 系列）、{@link #getType()}/
 *       {@link #setType(Material)}、{@link #getAmount()}/{@link #setAmount(int)}、
 *       {@link #getMaxStackSize()}、{@link #clone()}（深副本）、
 *       {@link #equals(Object)}/{@link #hashCode()}（type+amount+meta）、
 *       {@link #isSimilar(ItemStack)}（忽略 amount，比较 meta）、{@link #isEmpty()}、
 *       {@link #toString()}、{@link #serialize()}/{@link #deserialize(Map)}、
 *       {@link #asOne()}/{@link #asQuantity(int)}/{@link #add()}/{@link #subtract()}/
 *       {@link #withType(Material)}。</li>
 *   <li><b>ItemMeta / DataComponent（P2-05）</b>：{@link #getItemMeta()}/
 *       {@link #setItemMeta(ItemMeta)}/{@link #editMeta(java.util.function.Consumer)}，
 *       存储 {@code custom_name / item_name / lore / enchantments / damage /
 *       unbreakable / custom_model_data / custom_data / max_stack_size / repair_cost /
 *       enchantment_glint_override}；{@link #getDurability()} 与 {@code damage} 组件双向
 *       映射（真实 1.21 语义：durability = 已损耗值；{@link #setDurability(short)}
 *       写 damage 组件）。</li>
 *   <li><b>网络编码</b>：{@link #componentPatchBytes()} 返回真实 774
 *       DataComponentPatch 字节（带缓存），C++ 网络层经 JNI 取用
 *       （{@code InventoryBridge.itemComponents(slot)}）。</li>
 * </ul>
 *
 * <p><b>诚实未实现（UOE，消息写清缺什么）</b>：MaterialData / legacy byte data、
 * 物品翻译键 / i18n（{@link #translationKey()}）、稀有度与使用时长（ItemType 注册表
 * 未实现）、{@link #effectiveName()} / hoverEvent（需要物品默认名原型）、
 * can_break/can_place_on、
 * food/tool/equippable/attribute_modifiers 等组件、{@link #resetData}（需要物品默认
 * 组件原型）。
 */
public class ItemStack implements Cloneable,
        org.bukkit.configuration.serialization.ConfigurationSerializable,
        org.bukkit.Translatable,
        net.kyori.adventure.text.event.HoverEventSource<net.kyori.adventure.text.event.HoverEvent.ShowItem>,
        net.kyori.adventure.translation.Translatable,
        io.papermc.paper.persistence.PersistentDataViewHolder,
        io.papermc.paper.datacomponent.DataComponentHolder {

    /** 物品类型；真实存储。模组物品（{@link #isModItem()}）以 {@link Material#AIR} 作占位。 */
    private Material type;
    /** 数量；真实存储。 */
    private int amount;
    /** 模组物品 id（{@code ns:path}）；非 null 时本栈表示一个 Java 注册表登记的模组物品。 */
    private String modItemId;
    /** 模组物品的运行时 item registry id（协议 774 槽位编码用；{@code >= 1505}）。 */
    private int modRuntimeId;
    /**
     * 物品 meta（DataComponent 存储）；{@code null} = 没有任何组件（等价于空补丁）。
     * <b>不变量</b>：非 null 时 {@link ItemMetaImpl#isEmpty()} 恒为 false。
     */
    private ItemMetaImpl meta;
    /** DataComponentPatch 字节缓存（meta 以整体替换的方式更新，因此缓存安全）。 */
    private transient byte[] componentPatchCache;

    // ---------------------------------------------------------------- 构造器

    /** 以类型构造，数量 1。 */
    public ItemStack(final Material type) {
        this(type, 1);
    }

    /** 以类型 + 数量构造。 */
    public ItemStack(final Material type, final int amount) {
        this(type, amount, (short) 0);
    }

    /** 以类型 + 数量 + 耐久（= damage 组件）构造。 */
    public ItemStack(final Material type, final int amount, final short durability) {
        if (type == null) {
            throw new IllegalArgumentException("Cannot create ItemStack with null Material");
        }
        this.type = type;
        this.amount = amount;
        if (durability != 0) {
            meta().setDamage(durability);
        }
    }

    /**
     * 以类型 + 数量 + 耐久 + legacy data 构造。
     *
     * <p>legacy {@code Byte} data 属于 1.13 前 MaterialData 体系，本运行时无数据源，
     * 传入非 null 时明确 UOE。
     */
    public ItemStack(final Material type, final int amount, final short durability, final Byte data) {
        this(type, amount, durability);
        if (data != null) {
            throw nie("ItemStack(Material,int,short,Byte)",
                    "legacy MaterialData 数据体系（1.13 前 byte data）");
        }
    }

    /**
     * 构造一个模组物品栈（Java 注册表 {@code minecraft:item} 登记的 {@code ns:path} 物品）。
     *
     * <p>模组物品没有 Bukkit {@link Material} 常量：{@link #getType()} 返回占位的
     * {@link Material#AIR}，真实身份由 {@link #isModItem()}/{@link #getModItemId()} 给出；
     * {@link #isEmpty()}、{@link #isSimilar(ItemStack)}、{@link #getMaxStackSize()} 均按模组物品
     * 语义分支。协议 774 槽位用 {@code runtimeId}（{@link com.mcchajian.rt.inventory.ModItemRegistry}）
     * 编码，磁盘存档按 {@code ns:path} 保存。
     *
     * @param modItemId  模组物品 id（必须是已归一化的 {@code ns:path}，非 {@code minecraft:} 命名空间）
     * @param runtimeId  运行时 item registry id（{@code >= 1505}）
     * @param amount     数量
     */
    public static ItemStack modItem(final String modItemId, final int runtimeId, final int amount) {
        if (modItemId == null || modItemId.isEmpty()) {
            throw new IllegalArgumentException("modItemId is empty");
        }
        if (runtimeId <= 0) {
            throw new IllegalArgumentException("invalid mod item runtime id: " + runtimeId);
        }
        final ItemStack stack = new ItemStack(Material.AIR, amount);
        stack.modItemId = modItemId;
        stack.modRuntimeId = runtimeId;
        return stack;
    }

    /** 是否为模组物品栈（{@link #getModItemId()} 非 null）。 */
    public boolean isModItem() {
        return modItemId != null;
    }

    /** 模组物品 id（{@code ns:path}）；普通原版物品返回 null。 */
    public String getModItemId() {
        return modItemId;
    }

    /** 模组物品的运行时 item registry id；普通原版物品返回 0。 */
    public int getModItemRuntimeId() {
        return modRuntimeId;
    }

    /**
     * 复制构造器（深拷贝：meta 也复制）。
     *
     * @throws IllegalArgumentException {@code stack} 为 null
     */
    public ItemStack(final ItemStack stack) {
        if (stack == null) {
            throw new IllegalArgumentException("Cannot copy null ItemStack");
        }
        this.type = stack.type;
        this.amount = stack.amount;
        this.modItemId = stack.modItemId;
        this.modRuntimeId = stack.modRuntimeId;
        this.meta = (stack.meta == null) ? null : stack.meta.copy();
        // A network patch can be handed to external code. A copied stack owns its bytes.
        this.componentPatchCache = null;
    }

    // ---------------------------------------------------------------- 静态工厂

    /** 等价于 {@code new ItemStack(type)}（Paper API）。 */
    public static ItemStack of(final Material type) {
        return new ItemStack(type);
    }

    /** 等价于 {@code new ItemStack(type, amount)}（Paper API）。 */
    public static ItemStack of(final Material type, final int amount) {
        return new ItemStack(type, amount);
    }

    /** Paper 的「空物品」：AIR x0。 */
    public static ItemStack empty() {
        return new ItemStack(Material.AIR, 0);
    }

    // ---------------------------------------------------------------- meta 存储

    /** 可写 meta 引用（必要时创建；空 meta 会被归一化成 null，保证不变量）。 */
    private ItemMetaImpl meta() {
        if (meta == null) {
            meta = ItemMetaImpl.forType(type);
        }
        return meta;
    }

    /** 归一化：空 meta → null；同时失效补丁缓存。 */
    private void normalizeMeta() {
        componentPatchCache = null;
        if (meta != null && meta.isEmpty()) {
            meta = null;
        }
    }

    // ---------------------------------------------------------------- 类型/数量

    public Material getType() {
        return type;
    }

    public void setType(final Material type) {
        if (meta != null && this.type != type) {
            meta = meta.copyFor(type);
        }
        this.type = type;
        // 改类型即脱离模组物品身份（模组物品没有 Material 等价物）。
        this.modItemId = null;
        this.modRuntimeId = 0;
    }

    /** 返回改了类型的副本（类型相同则返回自身，与 Paper 语义一致）。 */
    public ItemStack withType(final Material type) {
        if (this.type == type && modItemId == null) {
            return this;
        }
        final ItemStack copy = clone();
        copy.setType(type);
        return copy;
    }

    public int getAmount() {
        return amount;
    }

    public void setAmount(final int amount) {
        this.amount = amount;
    }

    /** 耐久损耗值（= {@code damage} 组件；真实 1.21 语义）。 */
    public short getDurability() {
        return (short) Math.min(Short.MAX_VALUE, Math.max(0, damage()));
    }

    /** 写耐久损耗值（= {@code damage} 组件）。 */
    public void setDurability(final short durability) {
        meta().setDamage(durability);
        normalizeMeta();
    }

    /** 当前 damage 组件值（0 = 未损坏）。 */
    private int damage() {
        return meta == null ? 0 : meta.getDamage();
    }

    /**
     * 物品最大堆叠数：{@code max_stack_size} 组件优先（补丁 → 原型默认），
     * 无原型时回退原版 {@code Material} 数据（{@code reference/mcdata/items.json}）。
     */
    public int getMaxStackSize() {
        if (meta != null && meta.runtimeHasComponent(1)) {
            return (Integer) meta.runtimeDataComponent(1);
        }
        if (modItemId != null) {
            return 64;  // 模组物品原型：默认 64（无组件原型表）
        }
        final Material t = type;
        if (t == null) {
            return 64;
        }
        final int prototype = ItemComponentDefaults.maxStackSize(t);
        if (prototype > 0) {
            return prototype;
        }
        final String name = t.name();
        if (java.util.Arrays.binarySearch(MAX_STACK_16, name) >= 0) {
            return 16;
        }
        if (java.util.Arrays.binarySearch(MAX_STACK_1, name) >= 0) {
            return 1;
        }
        return 64;
    }

    // ---------------------------------------------------------------- 核心语义

    /** 空物品：AIR 或数量 <= 0（与 Paper 语义一致）；模组物品以模组身份 + 数量判定。 */
    public boolean isEmpty() {
        if (modItemId != null) {
            return amount <= 0;
        }
        return type == null || type == Material.AIR || amount <= 0;
    }

    /** 同类型且同 meta 视为相似（忽略数量）；模组物品按模组 id 比较。 */
    public boolean isSimilar(final ItemStack other) {
        if (other == this) {
            return true;
        }
        if (other == null) {
            return false;
        }
        if (modItemId != null || other.modItemId != null) {
            return modItemId != null && modItemId.equals(other.modItemId) && metaEquals(other);
        }
        return type == other.type && metaEquals(other);
    }

    /** meta 比较：双方都无组件 = 相等；一方有 = 不等；都有则深比较（含 custom_data）。 */
    private boolean metaEquals(final ItemStack other) {
        final ItemMetaImpl mine = this.meta;
        final ItemMetaImpl theirs = other.meta;
        if (mine == null || mine.isEmpty()) {
            return theirs == null || theirs.isEmpty();
        }
        return theirs != null && mine.deepEquals(theirs);
    }

    /** 深副本（type/amount/meta 全部复制）。 */
    @Override
    public ItemStack clone() {
        return new ItemStack(this);
    }

    /** 相等：type + amount + meta（Paper 语义）。 */
    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof ItemStack)) {
            return false;
        }
        final ItemStack other = (ItemStack) obj;
        return amount == other.amount && isSimilar(other);
    }

    @Override
    public int hashCode() {
        int hash = 7;
        hash = 31 * hash + (type == null ? 0 : type.hashCode());
        hash = 31 * hash + amount;
        hash = 31 * hash + (meta == null ? 0 : meta.hashCode());
        return hash;
    }

    /** 形如 {@code ItemStack{DIAMOND x64}}（有 meta 时追加组件摘要）。 */
    @Override
    public String toString() {
        final String name = modItemId != null ? "mod:" + modItemId : String.valueOf(type);
        if (meta == null) {
            return "ItemStack{" + name + " x" + amount + "}";
        }
        return "ItemStack{" + name + " x" + amount + " meta=" + meta.getAsString() + "}";
    }

    // ---------------------------------------------------------------- 数量变换（Paper API）

    /** 数量为 1 的副本。 */
    public ItemStack asOne() {
        return asQuantity(1);
    }

    /** 指定数量的副本；数量不变时返回自身。 */
    public ItemStack asQuantity(final int quantity) {
        if (quantity == amount) {
            return this;
        }
        if (quantity < 0) {
            throw new IllegalArgumentException("Quantity must be greater than or equal to 0: " + quantity);
        }
        final ItemStack copy = clone();
        copy.amount = quantity;
        return copy;
    }

    /** 数量 +1（原地）。 */
    public ItemStack add() {
        return add(1);
    }

    /** 数量 +amount（原地）。 */
    public ItemStack add(final int amount) {
        this.amount += amount;
        return this;
    }

    /** 数量 -1（原地）。 */
    public ItemStack subtract() {
        return subtract(1);
    }

    /** 数量 -amount（原地）。 */
    public ItemStack subtract(final int amount) {
        this.amount -= amount;
        return this;
    }

    // ==================================================================
    //  ItemMeta（真实实现）
    // ==================================================================

    /**
     * 读取 meta 的<b>副本</b>（Paper 语义：修改后必须 {@link #setItemMeta} 才写回）。
     *
     * @return 永不为 null；无组件时返回空 meta
     */
    public ItemMeta getItemMeta() {
        return meta == null ? ItemMetaImpl.forType(type) : meta.copy();
    }

    /** 是否有任何 meta 组件（真实值）。 */
    public boolean hasItemMeta() {
        return meta != null && !meta.isEmpty();
    }

    /**
     * 写回 meta（深拷贝存储）。
     *
     * @param itemMeta {@code null} = 清除所有组件；本运行时只接受
     *        {@link ItemMetaImpl}（{@link #getItemMeta()} 的返回值类型）
     * @return true = 已应用；false = 不支持的 meta 实现（不做静默丢弃，见 UOE 说明）
     */
    public boolean setItemMeta(final ItemMeta itemMeta) {
        if (itemMeta == null) {
            this.meta = null;
            this.componentPatchCache = null;
            return true;
        }
        if (!(itemMeta instanceof ItemMetaImpl)) {
            throw nie("setItemMeta(ItemMeta)",
                    "非 ItemMetaImpl 的 meta 实现（本运行时没有 CraftMetaItem 序列化/反序列化通路）");
        }
        final ItemMetaImpl incoming = ((ItemMetaImpl) itemMeta).copyFor(type);
        this.meta = incoming.isEmpty() ? null : incoming;
        this.componentPatchCache = null;
        return true;
    }

    /** 读副本 → 修改 → 写回（Paper API；返回内容是否变化）。 */
    public boolean editMeta(final java.util.function.Consumer<? super ItemMeta> consumer) {
        if (consumer == null) {
            throw new IllegalArgumentException("consumer == null");
        }
        final ItemMetaImpl copy = meta == null ? ItemMetaImpl.forType(type) : meta.copy();
        consumer.accept(copy);
        final boolean changed = !metaEqualsImpl(copy);
        if (changed) {
            this.meta = copy.isEmpty() ? null : copy.copy();
            this.componentPatchCache = null;
        }
        return changed;
    }

    /** 指定 meta 类型的 editMeta。 */
    public <M extends ItemMeta> boolean editMeta(final Class<M> metaClass,
            final java.util.function.Consumer<? super M> consumer) {
        if (metaClass == null || consumer == null) {
            throw new IllegalArgumentException("metaClass/consumer == null");
        }
        final ItemMetaImpl copy = meta == null ? ItemMetaImpl.forType(type) : meta.copy();
        if (!metaClass.isInstance(copy)) {
            return false;
        }
        @SuppressWarnings("unchecked")
        final M view = (M) copy;
        consumer.accept(view);
        final boolean changed = !metaEqualsImpl(copy);
        if (changed) {
            this.meta = copy.isEmpty() ? null : copy.copy();
            this.componentPatchCache = null;
        }
        return changed;
    }

    private boolean metaEqualsImpl(final ItemMetaImpl candidate) {
        if (meta == null || meta.isEmpty()) {
            return candidate.isEmpty();
        }
        return meta.deepEquals(candidate);
    }

    // ---------------------------------------------------------------- lore / 附魔便捷方法

    public java.util.List<String> getLore() {
        return getItemMeta().getLore();
    }

    public java.util.List<Component> lore() {
        return getItemMeta().lore();
    }

    public void setLore(final java.util.List<String> lore) {
        final ItemMetaImpl copy = meta == null ? ItemMetaImpl.forType(type) : meta.copy();
        copy.setLore(lore);
        this.meta = copy.isEmpty() ? null : copy;
        this.componentPatchCache = null;
    }

    public void lore(final java.util.List<? extends Component> lore) {
        final ItemMetaImpl copy = meta == null ? ItemMetaImpl.forType(type) : meta.copy();
        copy.lore(lore);
        this.meta = copy.isEmpty() ? null : copy;
        this.componentPatchCache = null;
    }

    public boolean containsEnchantment(final Enchantment enchantment) {
        return getItemMeta().hasEnchant(enchantment);
    }

    public int getEnchantmentLevel(final Enchantment enchantment) {
        return getItemMeta().getEnchantLevel(enchantment);
    }

    public Map<Enchantment, Integer> getEnchantments() {
        return getItemMeta().getEnchants();
    }

    public void addEnchantments(final Map<Enchantment, Integer> enchantments) {
        if (enchantments == null) {
            throw new IllegalArgumentException("enchantments == null");
        }
        final ItemMetaImpl copy = meta == null ? ItemMetaImpl.forType(type) : meta.copy();
        for (final Map.Entry<Enchantment, Integer> entry : enchantments.entrySet()) {
            copy.addEnchant(entry.getKey(), entry.getValue(), false);
        }
        this.meta = copy.isEmpty() ? null : copy;
        this.componentPatchCache = null;
    }

    public void addEnchantment(final Enchantment enchantment, final int level) {
        addEnchantments(Collections.singletonMap(enchantment, level));
    }

    public void addUnsafeEnchantments(final Map<Enchantment, Integer> enchantments) {
        if (enchantments == null) {
            throw new IllegalArgumentException("enchantments == null");
        }
        final ItemMetaImpl copy = meta == null ? ItemMetaImpl.forType(type) : meta.copy();
        for (final Map.Entry<Enchantment, Integer> entry : enchantments.entrySet()) {
            copy.addEnchant(entry.getKey(), entry.getValue(), true);
        }
        this.meta = copy.isEmpty() ? null : copy;
        this.componentPatchCache = null;
    }

    public void addUnsafeEnchantment(final Enchantment enchantment, final int level) {
        addUnsafeEnchantments(Collections.singletonMap(enchantment, level));
    }

    public int removeEnchantment(final Enchantment enchantment) {
        final ItemMetaImpl copy = meta == null ? null : meta.copy();
        if (copy == null) {
            return 0;
        }
        final int previous = copy.getEnchantLevel(enchantment);
        copy.removeEnchant(enchantment);
        this.meta = copy.isEmpty() ? null : copy;
        this.componentPatchCache = null;
        return previous;
    }

    public void removeEnchantments() {
        if (meta == null) {
            return;
        }
        final ItemMetaImpl copy = meta.copy();
        copy.removeEnchantments();
        this.meta = copy.isEmpty() ? null : copy;
        this.componentPatchCache = null;
    }

    // ---------------------------------------------------------------- 显示名

    /** 显示名：custom_name 优先，其次 item_name；未设置时诚实 UOE（缺物品默认名原型）。 */
    public Component displayName() {
        final ItemMetaImpl m = meta;
        if (m != null) {
            final Object customName = m.runtimeDataComponent(6);
            if (customName != null) {
                return (Component) customName;
            }
            final Object itemName = m.runtimeDataComponent(9);
            if (itemName != null) {
                return (Component) itemName;
            }
        }
        throw nie("displayName", "物品默认名原型 / Material→翻译键映射（ItemType 注册表未实现）");
    }

    /** 有效名：同 {@link #displayName()}（本运行时无物品默认名原型）。 */
    public Component effectiveName() {
        return displayName();
    }

    public net.kyori.adventure.text.event.HoverEvent<net.kyori.adventure.text.event.HoverEvent.ShowItem> asHoverEvent(
            final java.util.function.UnaryOperator<net.kyori.adventure.text.event.HoverEvent.ShowItem> op) {
        throw nie("asHoverEvent",
                "HoverEvent.ShowItem 需要物品默认名/组件 NBT 序列化（ItemType 注册表未实现）");
    }

    // ---------------------------------------------------------------- 序列化（含 meta）

    @Override
    public Map<String, Object> serialize() {
        final Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("v", Integer.valueOf(1));
        result.put("type", type == null ? null : type.name());
        if (modItemId != null) {
            result.put("mod_item", modItemId);
        }
        result.put("amount", Integer.valueOf(amount));
        final int damage = damage();
        result.put("durability", Short.valueOf((short) damage));
        if (meta != null && !meta.isEmpty()) {
            result.put("meta", meta.serialize());
        }
        return result;
    }

    /** 反序列化 {@link #serialize()} 的格式（meta 字段存在时恢复已实现组件）。 */
    @SuppressWarnings("unchecked")
    public static ItemStack deserialize(final Map<String, Object> args) {
        if (args == null) {
            throw new IllegalArgumentException("Cannot deserialize null map");
        }
        final Object modArg = args.get("mod_item");
        final Object modAmountArg = args.get("amount");
        final int modAmount = (modAmountArg instanceof Number) ? ((Number) modAmountArg).intValue() : 1;
        if (modArg instanceof String) {
            final String modId = com.mcchajian.rt.inventory.ModItemRegistry.normalizeId((String) modArg);
            final int runtimeId = com.mcchajian.rt.inventory.ModItemRegistry.runtimeIdOrAllocate(modId);
            if (modId == null || runtimeId <= 0) {
                throw new IllegalArgumentException("Unknown mod item in ItemStack map: " + modArg);
            }
            return modItem(modId, runtimeId, modAmount);
        }
        final Object typeName = args.get("type");
        if (!(typeName instanceof String)) {
            throw new IllegalArgumentException("Missing/invalid 'type' in ItemStack map: " + typeName);
        }
        final Material material;
        try {
            material = Material.valueOf((String) typeName);
        } catch (final IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown Material in ItemStack map: " + typeName, e);
        }
        final Object amountArg = args.get("amount");
        final int amount = (amountArg instanceof Number) ? ((Number) amountArg).intValue() : 1;
        final Object durabilityArg = args.get("durability");
        final short durability = (durabilityArg instanceof Number)
                ? ((Number) durabilityArg).shortValue() : (short) 0;
        final ItemStack stack = new ItemStack(material, amount, durability);
        final Object metaArg = args.get("meta");
        if (metaArg instanceof Map) {
            stack.applySerializedMeta((Map<String, Object>) metaArg);
        }
        return stack;
    }

    /** 应用 {@link ItemMetaImpl#serialize()} 的 map（只恢复已实现组件）。 */
    private void applySerializedMeta(final Map<String, Object> data) {
        final ItemMetaImpl m = meta();
        final Object name = data.get("custom-name");
        if (name instanceof String) {
            m.runtimeSetDataComponent(6, net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                    .deserialize((String) name));
        }
        final Object itemName = data.get("item-name");
        if (itemName instanceof String) {
            m.runtimeSetDataComponent(9, net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                    .deserialize((String) itemName));
        }
        final Object lore = data.get("lore");
        if (lore instanceof List) {
            final List<Component> lines = new ArrayList<>(((List<?>) lore).size());
            for (final Object line : (List<?>) lore) {
                if (line instanceof String) {
                    lines.add(net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                            .deserialize((String) line));
                }
            }
            m.runtimeSetDataComponent(11, lines.isEmpty() ? null : lines);
        }
        final Object enchants = data.get("enchantments");
        if (enchants instanceof Map) {
            for (final Map.Entry<?, ?> entry : ((Map<?, ?>) enchants).entrySet()) {
                if (!(entry.getKey() instanceof String) || !(entry.getValue() instanceof Number)) {
                    continue;
                }
                final String translationKey = (String) entry.getKey();
                final String path = translationKey.startsWith("enchantment.minecraft.")
                        ? translationKey.substring("enchantment.minecraft.".length())
                        : translationKey;
                final Enchantment enchantment = Enchantment.getByName(path);
                if (enchantment != null) {
                    m.addEnchant(enchantment, ((Number) entry.getValue()).intValue(), true);
                }
            }
        }
        if (data.get("stored-enchants") instanceof Map<?, ?> stored) {
            final Map<Enchantment, Integer> levels = new java.util.LinkedHashMap<>();
            stored.forEach((key, value) -> {
                if (key instanceof String path && value instanceof Number number) {
                    final Enchantment enchantment = Enchantment.getByName(
                            path.startsWith("minecraft:") ? path.substring(10) : path);
                    if (enchantment != null) levels.put(enchantment, number.intValue());
                }
            });
            m.runtimeSetDataComponent(41, levels);
        }
        final Object damage = data.get("damage");
        if (damage instanceof Number) {
            m.runtimeSetDataComponent(3, ((Number) damage).intValue());
        }
        if (Boolean.TRUE.equals(data.get("unbreakable"))) {
            m.runtimeSetDataComponent(4, Boolean.TRUE);
        }
        if (data.get("glider") instanceof Boolean value) m.runtimeSetDataComponent(34, value);
        if (Boolean.TRUE.equals(data.get("intangible-projectile"))) m.runtimeSetDataComponent(22, Boolean.TRUE);
        if (data.get("book-content") instanceof byte[] content) {
            int id = type == Material.WRITTEN_BOOK ? 53 : 52;
            m.runtimeSetDataComponent(id, com.mcchajian.rt.inventory.BookContents.fromDisk(id, content));
        }
        if (data.containsKey("block-entity-data") || data.containsKey("block-lock"))
            m.restoreSerializedBoxData((byte[]) data.get("block-entity-data"), (byte[]) data.get("block-lock"));
        if (data.get("container") instanceof java.util.List<?> contents)
            m.runtimeSetDataComponent(73, com.mcchajian.rt.inventory.ContainerContents.deserialize(contents));
        if (data.get("charged-projectiles") instanceof java.util.List<?> shots)
            m.runtimeSetDataComponent(47, com.mcchajian.rt.inventory.ChargedShots.deserialize(shots));
        final Object customModelData = data.get("custom-model-data");
        if (customModelData instanceof Number) {
            m.runtimeSetDataComponent(17, ((Number) customModelData).intValue());
        }
        final Object maxStackSize = data.get("max-stack-size");
        if (maxStackSize instanceof Number) {
            m.runtimeSetDataComponent(1, ((Number) maxStackSize).intValue());
        }
        final Object repairCost = data.get("repair-cost");
        if (repairCost instanceof Number) {
            m.runtimeSetDataComponent(19, ((Number) repairCost).intValue());
        }
        final Object glint = data.get("enchantment-glint-override");
        if (glint instanceof Boolean) {
            m.runtimeSetDataComponent(21, glint);
        }
        final Object customData = data.get("custom-data");
        if (customData instanceof byte[] bytes) {
            m.restoreSerializedCustomData(bytes, !data.containsKey("custom-data-version"));
        }
        normalizeMeta();
    }

    // ==================================================================
    //  PersistentDataContainer（custom_data 组件）
    // ==================================================================

    /**
     * 只读 PDC 视图（{@code custom_data.PublicBukkitValues}）。
     *
     * @return 非 null 视图；无 custom_data 时为空容器
     */
    @Override
    public io.papermc.paper.persistence.PersistentDataContainerView getPersistentDataContainer() {
        return new PdcView(() -> meta().getPersistentDataContainer());
    }

    /** 编辑 PDC：读副本 → 修改 → 写回（Paper API）。 */
    public boolean editPersistentDataContainer(final java.util.function.Consumer<PersistentDataContainer> consumer) {
        if (consumer == null) throw new IllegalArgumentException("consumer == null");
        if (isEmpty()) return false;
        final ItemMetaImpl copy = meta == null ? ItemMetaImpl.forType(type) : meta.copy();
        consumer.accept(copy.getPersistentDataContainer());
        // A plugin retaining its editor cannot mutate the committed component or its wire cache.
        this.meta = copy.isEmpty() ? null : copy.copy();
        this.componentPatchCache = null;
        return true;
    }

    // ==================================================================
    //  DataComponent API（Paper 1.21.11；默认层 = 物品原型默认组件表）
    //
    //  语义（对齐 CraftItemStack#getData/hasData/getDataTypes）：
    //      ItemStack 组件 = 物品原型默认组件（Item.components()）
    //                     + 本物品的 DataComponentPatch（= {@link #meta}）
    //  原型默认表来自 reference/mcdata/item_components.json（NMS 探针导出），
    //  由 com.mcchajian.rt.inventory.ItemComponentDefaults 求值（0 JNI）。
    // ==================================================================

    @Override
    public <T> T getData(final DataComponentType.Valued<T> type) {
        if (type == null) {
            throw new IllegalArgumentException("DataComponentType == null");
        }
        final int id = componentId(type);
        if (id < 0) {
            throw nie("getData", "非本运行时实现的 DataComponentType（无法映射注册 id）");
        }
        final ItemMetaImpl m = meta;
        if (m != null && m.runtimeHasComponent(id)) {
            if (id == 13 || id == 41) return cast(m.runtimeEnchantments(id));
            return cast(m.runtimeDataComponent(id));
        }
        final int itemIndex = ItemComponentDefaults.indexOf(this.type);
        if (itemIndex < 0) {
            return null;
        }
        return cast(ItemComponentDefaults.value(itemIndex, id));
    }

    @Override
    public <T> T getDataOrDefault(final DataComponentType.Valued<? extends T> type,
            final T defaultValue) {
        final T value = getData(type);
        return value == null ? defaultValue : value;
    }

    @Override
    public boolean hasData(final DataComponentType type) {
        if (type == null) {
            return false;
        }
        final int id = componentId(type);
        if (id < 0) {
            return false;
        }
        final ItemMetaImpl m = meta;
        if (m != null && m.runtimeHasComponent(id)) {
            return id != 34 || m.isGlider();
        }
        return ItemComponentDefaults.has(ItemComponentDefaults.indexOf(this.type), id);
    }

    public Set<DataComponentType> getDataTypes() {
        final Set<DataComponentType> types = new LinkedHashSet<>();
        final ItemMetaImpl m = meta;
        if (m != null) {
            for (final int id : PATCH_TYPE_IDS) {
                if (m.runtimeHasComponent(id)) {
                    addType(types, id);
                }
            }
        }
        final int itemIndex = ItemComponentDefaults.indexOf(this.type);
        if (itemIndex >= 0) {
            ItemComponentDefaults.forEachType(itemIndex,
                    id -> addType(types, id));
        }
        if (m != null && Boolean.FALSE.equals(m.runtimeDataComponent(34))) types.remove(DataComponentTypes.GLIDER);
        return types;
    }

    private static void addType(final Set<DataComponentType> types, final int id) {
        final DataComponentType type = DataComponentTypes.byId(id);
        if (type != null) {
            types.add(type);
        }
    }

    @Override
    public <T> void setData(final DataComponentType.Valued<T> type, final DataComponentBuilder<T> builder) {
        if (builder == null) {
            throw new IllegalArgumentException("builder == null");
        }
        setData(type, builder.build());
    }

    @Override
    public <T> void setData(final DataComponentType.Valued<T> type, final T value) {
        requireSupport(type);
        if (value == null) {
            throw new IllegalArgumentException("value == null（清空组件请用 unsetData）");
        }
        final ItemMetaImpl m = meta();
        m.runtimeSetDataComponent(componentId(type), value);
        normalizeMeta();
    }

    @Override
    public void setData(final DataComponentType.NonValued type) {
        requireSupport(type);
        final int id = componentId(type);
        if (id == 34) {
            setGliderComponent(true);
            return;
        }
        if (id != 4 && id != 22) {
            throw nie("setData(NonValued)", "该 NonValued DataComponentType 的语义");
        }
        meta().runtimeSetDataComponent(id, Boolean.TRUE);
        normalizeMeta();
    }

    private void setGliderComponent(final boolean value) {
        final boolean inherited = ItemComponentDefaults.has(ItemComponentDefaults.indexOf(type), 34);
        if (meta == null && value == inherited) return;
        meta().runtimeSetDataComponent(34, value == inherited ? null : Boolean.valueOf(value));
        normalizeMeta();
    }

    public void unsetData(final DataComponentType type) {
        if (type == null) {
            throw new IllegalArgumentException("DataComponentType == null");
        }
        final int id = componentId(type);
        if (id == 34) {
            setGliderComponent(false);
            return;
        }
        final ItemMetaImpl m = meta;
        if (m == null || id < 0 || !isPatchTracked(id)) {
            return;
        }
        m.runtimeSetDataComponent(id, null);
        normalizeMeta();
    }

    /**
     * 清除补丁值，恢复为**物品原型默认值**（Paper 1.21.11 {@code resetData} 语义）。
     *
     * <p>默认值来自 {@link ItemComponentDefaults}（NMS 导出表）；无原型/非 item 的
     * Material 上 resetData 等于 unsetData（本就没有默认值可恢复）。
     */
    public void resetData(final DataComponentType type) {
        if (type == null) {
            throw new IllegalArgumentException("DataComponentType == null");
        }
        final int id = componentId(type);
        if (id < 0) {
            throw nie("resetData", "非本运行时实现的 DataComponentType（无法映射注册 id）");
        }
        final ItemMetaImpl m = meta;
        if (m == null || !isPatchTracked(id) || !m.runtimeHasComponent(id)) {
            return;
        }
        m.runtimeSetDataComponent(id, null);
        normalizeMeta();
    }

    public void copyDataFrom(final ItemStack source,
            final java.util.function.Predicate<DataComponentType> filter) {
        if (source == null || filter == null) {
            throw new IllegalArgumentException("source/filter == null");
        }
        if (source.meta == null) {
            return;
        }
        final ItemMetaImpl m = meta();
        // 只复制**补丁**组件（原型默认不随物品复制，与 Paper 的 patch 语义一致）。
        for (final int id : PATCH_TYPE_IDS) {
            if (!source.meta.runtimeHasComponent(id)) {
                continue;
            }
            final DataComponentType type = DataComponentTypes.byId(id);
            if (type == null || !filter.test(type)) {
                continue;
            }
            m.runtimeSetDataComponent(id, source.meta.runtimeDataComponent(id));
        }
        normalizeMeta();
    }

    /**
     * 该组件是否被本物品的补丁改成**非默认值**（Paper {@code hasNonDefault} 语义）。
     *
     * <p>读原型默认层求值后与补丁值比较；原型值对象未实现的组件（如
     * attribute_modifiers）只要补丁里有值就按 overridden（无法证明等于默认）。
     */
    public boolean isDataOverridden(final DataComponentType type) {
        if (isEmpty() || type == null) {
            return false;
        }
        final int id = componentId(type);
        if (id < 0) {
            return false;
        }
        final ItemMetaImpl m = meta;
        if (m == null || !isPatchTracked(id) || !m.runtimeHasComponent(id)) {
            return false;
        }
        final int itemIndex = ItemComponentDefaults.indexOf(this.type);
        if (id == 34) return m.isGlider() != ItemComponentDefaults.has(itemIndex, id);
        if (itemIndex < 0 || !ItemComponentDefaults.has(itemIndex, id)) {
            return true;
        }
        if (!ItemComponentDefaults.isImplemented(itemIndex, id)) {
            return true;
        }
        final Object patchValue = m.runtimeDataComponent(id);
        final Object defaultValue = ItemComponentDefaults.value(itemIndex, id);
        return !java.util.Objects.equals(defaultValue, patchValue);
    }

    /** 补丁实际存储的组件 id（与 {@link ItemMetaImpl#runtimeDataComponent} 一致）。 */
    private static boolean isPatchTracked(final int id) {
        for (final int tracked : PATCH_TYPE_IDS) {
            if (tracked == id) {
                return true;
            }
        }
        return false;
    }

    public boolean matchesWithoutData(final ItemStack other,
            final Set<DataComponentType> types) {
        return matchesWithoutData(other, types, false);
    }

    public boolean matchesWithoutData(final ItemStack other, final Set<DataComponentType> types,
            final boolean ignoreCount) {
        if (other == null) {
            return false;
        }
        if (!ignoreCount && amount != other.amount) {
            return false;
        }
        if (type != other.type) {
            return false;
        }
        final ItemMetaImpl mine = meta == null ? ItemMetaImpl.forType(type) : meta.copy();
        final ItemMetaImpl theirs = other.meta == null ? ItemMetaImpl.forType(other.type) : other.meta.copy();
        for (final DataComponentType t : types) {
            clearComponent(mine, t);
            clearComponent(theirs, t);
        }
        return mine.deepEquals(theirs);
    }

    private void clearComponent(final ItemMetaImpl m, final DataComponentType type) {
        final int id = componentId(type);
        if (id >= 0) {
            m.runtimeSetDataComponent(id, null);
        }
    }

    /** 该组件类型是否由本运行时实现（未实现的常量是 null，或非 已支持 id）。 */
    private static void requireSupport(final DataComponentType type) {
        if (type == null) {
            throw new IllegalArgumentException(
                    "DataComponentType == null（1.21.11 的 96 个 paper-api 常量已全部实例化"
                            + "（DataComponentTypes.byId）；null 只可能是插件自造的非法对象）");
        }
        final int id = componentId(type);
        switch (id) {
            case 1:
            case 3:
            case 4:
            case 6:
            case 9:
            case 13:
            case 41:
            case 19:
            case 21:
            case 22:
            case 34:
            case 47:
            case 49:
            case 51:
            case 52:
            case 53:
            case 67:
            case 73:
                return;
            default:
                // 读路径已按原型默认表实现（getData/getDataTypes/hasData）；
                // 写路径仍只支持能被 patch 线缆编码的组件，其余明确拒绝。
                throw nie("setData", "该组件的补丁写入编码（真实线缆 id=" + id
                        + "；读路径 / 原型默认值已实现，见 getData）");
        }
    }

    /** {@link ItemMetaImpl} 补丁实际存储的组件 id（真实 774 patch 编码支持集）。 */
    private static final int[] PATCH_TYPE_IDS = {0, 1, 3, 4, 6, 9, 11, 13, 17, 19, 21, 22, 34, 41, 47, 49, 51, 52, 53, 67, 73};

    /** 真实线缆 id；非本运行时类型对象返回 -1。 */
    private static int componentId(final DataComponentType type) {
        if (type instanceof com.mcchajian.rt.inventory.ComponentTypeImpl.Valued) {
            return ((com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<?>) type).networkId();
        }
        if (type instanceof com.mcchajian.rt.inventory.ComponentTypeImpl.NonValued) {
            return ((com.mcchajian.rt.inventory.ComponentTypeImpl.NonValued) type).networkId();
        }
        return -1;
    }

    @SuppressWarnings("unchecked")
    private static <T> T cast(final Object value) {
        return (T) value;
    }

    private static Component castComponent(final Object value) {
        if (!(value instanceof Component)) {
            throw new IllegalArgumentException("组件值类型不符（期望 Component）: " + value.getClass());
        }
        return (Component) value;
    }

    private static Integer castInteger(final Object value) {
        if (!(value instanceof Integer)) {
            throw new IllegalArgumentException("组件值类型不符（期望 Integer）: " + value.getClass());
        }
        return (Integer) value;
    }

    private static Boolean castBoolean(final Object value) {
        if (!(value instanceof Boolean)) {
            throw new IllegalArgumentException("组件值类型不符（期望 Boolean）: " + value.getClass());
        }
        return (Boolean) value;
    }

    // ==================================================================
    //  网络编码（P2-05）
    // ==================================================================

    /**
     * 本物品的 {@code DataComponentPatch} 字节（协议 774，真实线缆格式）。
     *
     * <p>空组件返回 {@code {0,0}}；结果按 meta 整体替换语义<b>缓存</b>，
     * 网络同步（46 槽 0x12 / 单槽 0x6A / 掉落物 Set Entity Data 0x61）直接复用。
     *
     * @return 补丁字节（永不 null）
     */
    public byte[] componentPatchBytes() {
        if (meta == null) {
            return ItemComponentCodec.EMPTY_PATCH;
        }
        byte[] cached = componentPatchCache;
        if (cached == null) {
            cached = ItemComponentCodec.encodePatch(meta);
            componentPatchCache = cached;
        }
        return cached;
    }

    /** 完整 ItemStack 线缆字节（count+itemId+patch），诊断/自检用（网络层按槽拼装）。 */
    public byte[] serializeToWireBytes(final int itemRegistryId) {
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(16);
        if (isEmpty() || itemRegistryId <= 0) {
            out.write(0);
            return out.toByteArray();
        }
        writeVarInt(out, amount);
        writeVarInt(out, itemRegistryId);
        out.writeBytes(componentPatchBytes());
        return out.toByteArray();
    }

    private static void writeVarInt(final java.io.ByteArrayOutputStream out, final int value) {
        int v = value;
        while ((v & 0xFFFFFF80) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v & 0x7F);
    }

    // ==================================================================
    //  诚实未实现（UOE，消息写清缺什么）
    // ==================================================================

    public org.bukkit.material.MaterialData getData() {
        throw nie("getData", "legacy MaterialData 数据体系（1.13 前 byte data）");
    }

    public void setData(final org.bukkit.material.MaterialData data) {
        throw nie("setData", "legacy MaterialData 数据体系（1.13 前 byte data）");
    }

    public String getI18NDisplayName() {
        throw nie("getI18NDisplayName", "语言文件/客户端 i18n 数据源");
    }

    public String getTranslationKey() {
        throw nie("getTranslationKey", "Material.translationKey（生成壳为 stub，无翻译键数据源）");
    }

    @Override
    public String translationKey() {
        throw nie("translationKey", "Material.translationKey（生成壳为 stub，无翻译键数据源）");
    }

    public io.papermc.paper.inventory.ItemRarity getRarity() {
        throw nie("getRarity", "物品稀有度数据（ItemType/注册表未实现）");
    }

    public int getMaxItemUseDuration() {
        throw nie("getMaxItemUseDuration", "物品使用时长数据（ItemType/注册表未实现）");
    }

    public int getMaxItemUseDuration(final org.bukkit.entity.LivingEntity livingEntity) {
        throw nie("getMaxItemUseDuration(LivingEntity)", "物品使用时长数据（ItemType/注册表未实现）");
    }

    public ItemStack enchantWithLevels(final int levels, final boolean allowTreasure,
            final java.util.Random random) {
        throw nie("enchantWithLevels", "附魔算法（enchantment table 算法与附魔随机表未实现）");
    }

    public ItemStack enchantWithLevels(final int levels,
            final io.papermc.paper.registry.set.RegistryKeySet<Enchantment> keySet,
            final java.util.Random random) {
        throw nie("enchantWithLevels(RegistryKeySet)", "附魔算法（enchantment table 算法未实现）");
    }

    public boolean isRepairableBy(final ItemStack repairMaterial) {
        throw nie("isRepairableBy", "物品 repair 数据（ItemType/repairable 组件未实现）");
    }

    public boolean canRepair(final ItemStack toBeRepaired) {
        throw nie("canRepair", "物品 repair 数据（ItemType/repairable 组件未实现）");
    }

    public ItemStack damage(final int amount, final org.bukkit.entity.LivingEntity livingEntity) {
        throw nie("damage", "耐久损坏语义（需要 max_damage 组件与耐久扣减规则）");
    }

    public java.util.List<Component> computeTooltipLines(
            final io.papermc.paper.inventory.tooltip.TooltipContext tooltipContext,
            final org.bukkit.entity.Player player) {
        throw nie("computeTooltipLines", "物品默认组件原型与客户端 tooltip 数据");
    }

    /** 本运行时的物品都是现代 Material，没有 legacy 数据需要转换 → 返回自身。 */
    public ItemStack ensureServerConversions() {
        return this;
    }

    public byte[] serializeAsBytes() {
        return ItemStackBytes.encode(this);
    }

    public static ItemStack deserializeBytes(final byte[] bytes) {
        return ItemStackBytes.decode(bytes);
    }

    public static byte[] serializeItemsAsBytes(final java.util.Collection<ItemStack> items) {
        return ItemStackBytes.encodeAll(items);
    }

    public static byte[] serializeItemsAsBytes(final ItemStack[] items) {
        return ItemStackBytes.encodeAll(java.util.Arrays.asList(items));
    }

    public static ItemStack[] deserializeItemsFromBytes(final byte[] bytes) {
        return ItemStackBytes.decodeAll(bytes);
    }

    // ---------------------------------------------------------------- 内部工具

    /** 统一构造「诚实未实现」异常，消息写清缺什么。 */
    private static UnsupportedOperationException nie(final String method, final String missing) {
        return new UnsupportedOperationException("not implemented: ItemStack." + method + "（缺 " + missing + "）");
    }

    // ---------------------------------------------------------------- 最大堆叠数例外表（生成数据，勿手改）

    private static final java.lang.String[] MAX_STACK_1 = {
        "ACACIA_BOAT", "ACACIA_CHEST_BOAT", "AXOLOTL_BUCKET", "BAMBOO_CHEST_RAFT", "BAMBOO_RAFT", "BEETROOT_SOUP",
        "BIRCH_BOAT", "BIRCH_CHEST_BOAT", "BLACK_BED", "BLACK_BUNDLE", "BLACK_HARNESS", "BLACK_SHULKER_BOX",
        "BLUE_BED", "BLUE_BUNDLE", "BLUE_HARNESS", "BLUE_SHULKER_BOX", "BORDURE_INDENTED_BANNER_PATTERN", "BOW",
        "BROWN_BED", "BROWN_BUNDLE", "BROWN_HARNESS", "BROWN_SHULKER_BOX", "BRUSH", "BUNDLE", "CAKE",
        "CARROT_ON_A_STICK", "CHAINMAIL_BOOTS", "CHAINMAIL_CHESTPLATE", "CHAINMAIL_HELMET", "CHAINMAIL_LEGGINGS",
        "CHERRY_BOAT", "CHERRY_CHEST_BOAT", "CHEST_MINECART", "COD_BUCKET", "COMMAND_BLOCK_MINECART", "COPPER_AXE",
        "COPPER_BOOTS", "COPPER_CHESTPLATE", "COPPER_HELMET", "COPPER_HOE", "COPPER_HORSE_ARMOR",
        "COPPER_LEGGINGS", "COPPER_NAUTILUS_ARMOR", "COPPER_PICKAXE", "COPPER_SHOVEL", "COPPER_SPEAR",
        "COPPER_SWORD", "CREEPER_BANNER_PATTERN", "CROSSBOW", "CYAN_BED", "CYAN_BUNDLE", "CYAN_HARNESS",
        "CYAN_SHULKER_BOX", "DARK_OAK_BOAT", "DARK_OAK_CHEST_BOAT", "DEBUG_STICK", "DIAMOND_AXE", "DIAMOND_BOOTS",
        "DIAMOND_CHESTPLATE", "DIAMOND_HELMET", "DIAMOND_HOE", "DIAMOND_HORSE_ARMOR", "DIAMOND_LEGGINGS",
        "DIAMOND_NAUTILUS_ARMOR", "DIAMOND_PICKAXE", "DIAMOND_SHOVEL", "DIAMOND_SPEAR", "DIAMOND_SWORD", "ELYTRA",
        "ENCHANTED_BOOK", "FIELD_MASONED_BANNER_PATTERN", "FISHING_ROD", "FLINT_AND_STEEL",
        "FLOWER_BANNER_PATTERN", "FLOW_BANNER_PATTERN", "FURNACE_MINECART", "GLOBE_BANNER_PATTERN", "GOAT_HORN",
        "GOLDEN_AXE", "GOLDEN_BOOTS", "GOLDEN_CHESTPLATE", "GOLDEN_HELMET", "GOLDEN_HOE", "GOLDEN_HORSE_ARMOR",
        "GOLDEN_LEGGINGS", "GOLDEN_NAUTILUS_ARMOR", "GOLDEN_PICKAXE", "GOLDEN_SHOVEL", "GOLDEN_SPEAR",
        "GOLDEN_SWORD", "GRAY_BED", "GRAY_BUNDLE", "GRAY_HARNESS", "GRAY_SHULKER_BOX", "GREEN_BED", "GREEN_BUNDLE",
        "GREEN_HARNESS", "GREEN_SHULKER_BOX", "GUSTER_BANNER_PATTERN", "HOPPER_MINECART", "IRON_AXE", "IRON_BOOTS",
        "IRON_CHESTPLATE", "IRON_HELMET", "IRON_HOE", "IRON_HORSE_ARMOR", "IRON_LEGGINGS", "IRON_NAUTILUS_ARMOR",
        "IRON_PICKAXE", "IRON_SHOVEL", "IRON_SPEAR", "IRON_SWORD", "JUNGLE_BOAT", "JUNGLE_CHEST_BOAT",
        "KNOWLEDGE_BOOK", "LAVA_BUCKET", "LEATHER_BOOTS", "LEATHER_CHESTPLATE", "LEATHER_HELMET",
        "LEATHER_HORSE_ARMOR", "LEATHER_LEGGINGS", "LIGHT_BLUE_BED", "LIGHT_BLUE_BUNDLE", "LIGHT_BLUE_HARNESS",
        "LIGHT_BLUE_SHULKER_BOX", "LIGHT_GRAY_BED", "LIGHT_GRAY_BUNDLE", "LIGHT_GRAY_HARNESS",
        "LIGHT_GRAY_SHULKER_BOX", "LIME_BED", "LIME_BUNDLE", "LIME_HARNESS", "LIME_SHULKER_BOX",
        "LINGERING_POTION", "MACE", "MAGENTA_BED", "MAGENTA_BUNDLE", "MAGENTA_HARNESS", "MAGENTA_SHULKER_BOX",
        "MANGROVE_BOAT", "MANGROVE_CHEST_BOAT", "MILK_BUCKET", "MINECART", "MOJANG_BANNER_PATTERN",
        "MUSHROOM_STEW", "MUSIC_DISC_11", "MUSIC_DISC_13", "MUSIC_DISC_5", "MUSIC_DISC_BLOCKS", "MUSIC_DISC_CAT",
        "MUSIC_DISC_CHIRP", "MUSIC_DISC_CREATOR", "MUSIC_DISC_CREATOR_MUSIC_BOX", "MUSIC_DISC_FAR",
        "MUSIC_DISC_LAVA_CHICKEN", "MUSIC_DISC_MALL", "MUSIC_DISC_MELLOHI", "MUSIC_DISC_OTHERSIDE",
        "MUSIC_DISC_PIGSTEP", "MUSIC_DISC_PRECIPICE", "MUSIC_DISC_RELIC", "MUSIC_DISC_STAL", "MUSIC_DISC_STRAD",
        "MUSIC_DISC_TEARS", "MUSIC_DISC_WAIT", "MUSIC_DISC_WARD", "NETHERITE_AXE", "NETHERITE_BOOTS",
        "NETHERITE_CHESTPLATE", "NETHERITE_HELMET", "NETHERITE_HOE", "NETHERITE_HORSE_ARMOR", "NETHERITE_LEGGINGS",
        "NETHERITE_NAUTILUS_ARMOR", "NETHERITE_PICKAXE", "NETHERITE_SHOVEL", "NETHERITE_SPEAR", "NETHERITE_SWORD",
        "OAK_BOAT", "OAK_CHEST_BOAT", "ORANGE_BED", "ORANGE_BUNDLE", "ORANGE_HARNESS", "ORANGE_SHULKER_BOX",
        "PALE_OAK_BOAT", "PALE_OAK_CHEST_BOAT", "PIGLIN_BANNER_PATTERN", "PINK_BED", "PINK_BUNDLE", "PINK_HARNESS",
        "PINK_SHULKER_BOX", "POTION", "POWDER_SNOW_BUCKET", "PUFFERFISH_BUCKET", "PURPLE_BED", "PURPLE_BUNDLE",
        "PURPLE_HARNESS", "PURPLE_SHULKER_BOX", "RABBIT_STEW", "RED_BED", "RED_BUNDLE", "RED_HARNESS",
        "RED_SHULKER_BOX", "SADDLE", "SALMON_BUCKET", "SHEARS", "SHIELD", "SHULKER_BOX", "SKULL_BANNER_PATTERN",
        "SPLASH_POTION", "SPRUCE_BOAT", "SPRUCE_CHEST_BOAT", "SPYGLASS", "STONE_AXE", "STONE_HOE", "STONE_PICKAXE",
        "STONE_SHOVEL", "STONE_SPEAR", "STONE_SWORD", "SUSPICIOUS_STEW", "TADPOLE_BUCKET", "TNT_MINECART",
        "TOTEM_OF_UNDYING", "TRIDENT", "TROPICAL_FISH_BUCKET", "TURTLE_HELMET", "WARPED_FUNGUS_ON_A_STICK",
        "WATER_BUCKET", "WHITE_BED", "WHITE_BUNDLE", "WHITE_HARNESS", "WHITE_SHULKER_BOX", "WOLF_ARMOR",
        "WOODEN_AXE", "WOODEN_HOE", "WOODEN_PICKAXE", "WOODEN_SHOVEL", "WOODEN_SPEAR", "WOODEN_SWORD",
        "WRITABLE_BOOK", "YELLOW_BED", "YELLOW_BUNDLE", "YELLOW_HARNESS", "YELLOW_SHULKER_BOX",
    };

    /**
     * 原版物品最大堆叠数为 16 的 Material 名（来源同上，stackSize==16 的 49 项：)
     * 告示牌/床/旗帜/空桶/雪球/鸡蛋/末影珍珠/蜂蜜瓶等）。
     */
    private static final java.lang.String[] MAX_STACK_16 = {
        "ACACIA_HANGING_SIGN", "ACACIA_SIGN", "ARMOR_STAND", "BAMBOO_HANGING_SIGN", "BAMBOO_SIGN",
        "BIRCH_HANGING_SIGN", "BIRCH_SIGN", "BLACK_BANNER", "BLUE_BANNER", "BLUE_EGG", "BROWN_BANNER", "BROWN_EGG",
        "BUCKET", "CHERRY_HANGING_SIGN", "CHERRY_SIGN", "CRIMSON_HANGING_SIGN", "CRIMSON_SIGN", "CYAN_BANNER",
        "DARK_OAK_HANGING_SIGN", "DARK_OAK_SIGN", "EGG", "ENDER_PEARL", "GRAY_BANNER", "GREEN_BANNER",
        "HONEY_BOTTLE", "JUNGLE_HANGING_SIGN", "JUNGLE_SIGN", "LIGHT_BLUE_BANNER", "LIGHT_GRAY_BANNER",
        "LIME_BANNER", "MAGENTA_BANNER", "MANGROVE_HANGING_SIGN", "MANGROVE_SIGN", "OAK_HANGING_SIGN", "OAK_SIGN",
        "ORANGE_BANNER", "PALE_OAK_HANGING_SIGN", "PALE_OAK_SIGN", "PINK_BANNER", "PURPLE_BANNER", "RED_BANNER",
        "SNOWBALL", "SPRUCE_HANGING_SIGN", "SPRUCE_SIGN", "WARPED_HANGING_SIGN", "WARPED_SIGN", "WHITE_BANNER",
        "WRITTEN_BOOK", "YELLOW_BANNER",
    };
}
