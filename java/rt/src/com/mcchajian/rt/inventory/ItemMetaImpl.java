package com.mcchajian.rt.inventory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.Repairable;
import org.bukkit.persistence.PersistentDataContainer;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/**
 * {@link ItemMeta} 真实实现（1.21.11 DataComponent 模型）。
 *
 * <p>存储的是 6 个<b>必须支持</b>的组件 + 3 个顺带真实实现的组件：
 * <table border="1">
 *   <caption>组件 → Java API 映射</caption>
 *   <tr><th>组件（真实线缆 id）</th><th>Java 字段</th><th>Bukkit API</th></tr>
 *   <tr><td>{@code custom_name}(6)</td><td>{@link #customName}</td><td>setDisplayName/customName</td></tr>
 *   <tr><td>{@code item_name}(9)</td><td>{@link #itemName}</td><td>setItemName/itemName</td></tr>
 *   <tr><td>{@code lore}(11)</td><td>{@link #lore}</td><td>setLore/lore</td></tr>
 *   <tr><td>{@code enchantments}(13)</td><td>{@link #enchantments}</td><td>addEnchant/getEnchants</td></tr>
 *   <tr><td>{@code damage}(3)</td><td>{@link #damage}</td><td>isDamageable/setDamage、ItemStack 耐久</td></tr>
 *   <tr><td>{@code unbreakable}(4)</td><td>{@link #unbreakable}</td><td>setUnbreakable</td></tr>
 *   <tr><td>{@code custom_data}(0)</td><td>{@link #customData}</td><td>getPersistentDataContainer</td></tr>
 *   <tr><td>{@code custom_model_data}(17)</td><td>{@link #customModelData}</td><td>setCustomModelData</td></tr>
 *   <tr><td>{@code max_stack_size}(1)</td><td>{@link #maxStackSize}</td><td>setMaxStackSize</td></tr>
 *   <tr><td>{@code repair_cost}(19)</td><td>{@link #repairCost}</td><td>setRepairCost</td></tr>
 *   <tr><td>{@code enchantment_glint_override}(21)</td><td>{@link #glintOverride}</td><td>setEnchantmentGlintOverride</td></tr>
 * </table>
 *
 * <p><b>诚实未实现（UOE，消息写清缺什么）</b>：物品旗帜/隐藏 tooltip（tooltip_display）、
 * 属性修饰符、食物/工具/可装备/唱片机/使用冷却/使用次数、can_break/can_place_on、
 * legacy CustomItemTagContainer、本地化名、附魔冲突判定（exclusive_set 数据未接入）、
 * custom_model_data 的 flags/strings/colors 列表（只支持 legacy int）。
 */
public sealed class ItemMetaImpl implements ItemMeta, Damageable, Repairable permits BookEnchantments, BookMetaImpl, RocketMeta, StewMeta, CrossbowMetaImpl, PotionMetaImpl, ShulkerMeta {

    /** {@code custom_name}（显示名）。 */
    Component customName;
    /** {@code item_name}（物品自身名，Paper 1.20.5+ 语义）。 */
    Component itemName;
    /** {@code lore}（空 = 无）。 */
    List<Component> lore;
    /** {@code enchantments}（按真实线缆 id 排序，保证序列化确定性）。 */
    TreeMap<Enchantment, Integer> enchantments;
    TreeMap<Enchantment, Integer> storedEnchantments;
    /** {@code damage}（耐久损耗值）。 */
    Integer damage;
    /** {@code unbreakable}（存在即不可破坏）。 */
    boolean unbreakable;
    // Unit patch. null inherits the material, true adds, false removes.
    Boolean glider;
    /** {@code custom_model_data}（legacy int 语义 = floats[0]）。 */
    Integer customModelData;
    /** {@code max_stack_size}。 */
    Integer maxStackSize;
    /** {@code repair_cost}。 */
    Integer repairCost;
    /** {@code enchantment_glint_override}。 */
    Boolean glintOverride;
    boolean intangibleProjectile;
    ChargedShots chargedShots;
    ContainerContents containerContents;
    ShulkerData boxValues;
    ShulkerData boxLock;
    BasePotionContents potionContents;
    StewEffects stewEffects;
    RocketFlight rocket;
    BookContents book;
    /** {@code trim}（盔甲纹饰；null = 无）。 */
    ArmorTrimValue trim;
    private static final String PUBLIC_VALUES = "PublicBukkitValues";

    /** The full custom_data component can contain non-Bukkit fields alongside plugin data. */
    Nbt.CompoundTag customData;
    /** 数据版本（legacy CraftMetaItem 语义；只保存，不参与编码）。 */
    int version;
    /** Plugin data view for the current component. */
    private transient McPersistentDataContainer persistentDataContainer;

    public ItemMetaImpl() {
    }

    /** 深拷贝（{@code getItemMeta()}/{@code clone()} 都用它，保证副本语义）。 */
    public ItemMetaImpl copy() {
        if (this instanceof ShulkerMeta box) return copyInto(new ShulkerMeta(box.material));
        if (this instanceof CrossbowMetaImpl) return copyInto(new CrossbowMetaImpl());
        if (this instanceof BookMetaImpl value) return copyInto(new BookMetaImpl(value.signed));
        if (this instanceof RocketMeta) return copyInto(new RocketMeta());
        if (this instanceof StewMeta) return copyInto(new StewMeta());
        if (this instanceof PotionMetaImpl) return copyInto(new PotionMetaImpl());
        return copyInto(this instanceof BookEnchantments ? new BookEnchantments() : new ItemMetaImpl());
    }

    public static ItemMetaImpl forType(final org.bukkit.Material type) {
        if (ContainerContents.isShulker(type)) return new ShulkerMeta(type);
        if (type == org.bukkit.Material.CROSSBOW) return new CrossbowMetaImpl();
        if (type == org.bukkit.Material.WRITTEN_BOOK || type == org.bukkit.Material.WRITABLE_BOOK)
            return new BookMetaImpl(type == org.bukkit.Material.WRITTEN_BOOK);
        if (type == org.bukkit.Material.FIREWORK_ROCKET) return new RocketMeta();
        if (type == org.bukkit.Material.SUSPICIOUS_STEW) return new StewMeta();
        if (type == org.bukkit.Material.POTION || type == org.bukkit.Material.SPLASH_POTION
                || type == org.bukkit.Material.LINGERING_POTION || type == org.bukkit.Material.TIPPED_ARROW)
            return new PotionMetaImpl();
        return type == org.bukkit.Material.ENCHANTED_BOOK ? new BookEnchantments() : new ItemMetaImpl();
    }

    public void restoreSerializedBoxData(byte[] values, byte[] lock) {
        if (!(this instanceof ShulkerMeta)) throw new IllegalArgumentException("Expected shulker metadata");
        var nextValues = values == null ? null : ShulkerData.fromDisk(ItemComponentCodec.BLOCK_ENTITY_DATA, values);
        var nextLock = lock == null ? null : ShulkerData.fromDisk(ItemComponentCodec.LOCK, lock);
        boxValues = nextValues;
        boxLock = nextLock;
    }

    public ItemMetaImpl copyFor(final org.bukkit.Material type) {
        return copyInto(forType(type));
    }

    private ItemMetaImpl copyInto(final ItemMetaImpl copy) {
        copy.customName = customName;
        copy.itemName = itemName;
        copy.lore = (lore == null) ? null : new ArrayList<>(lore);
        copy.enchantments = (enchantments == null)
                ? null : new TreeMap<>(enchantments);
        copy.storedEnchantments = storedEnchantments == null ? null : new TreeMap<>(storedEnchantments);
        copy.damage = damage;
        copy.unbreakable = unbreakable;
        copy.glider = glider;
        copy.customModelData = customModelData;
        copy.maxStackSize = maxStackSize;
        copy.repairCost = repairCost;
        copy.glintOverride = glintOverride;
        copy.intangibleProjectile = intangibleProjectile;
        copy.chargedShots = chargedShots;
        copy.containerContents = containerContents;
        copy.boxValues = boxValues;
        copy.boxLock = boxLock;
        copy.potionContents = potionContents;
        copy.stewEffects = stewEffects;
        copy.rocket = rocket;
        copy.book = this instanceof BookMetaImpl && !(copy instanceof BookMetaImpl) ? null : book;
        if (copy instanceof BookMetaImpl target && book != null &&
                target.signed != (book instanceof BookContents.Signed)) {
            if (!(this instanceof BookMetaImpl)) throw new IllegalArgumentException("Mismatched book component");
            target.convert();
        }
        copy.trim = trim;
        copy.customData = (customData == null) ? null : Nbt.copyCompound(customData);
        copy.version = version;
        return copy;
    }

    /** 是否没有任何组件（{@code ItemStack.hasItemMeta()} 语义）。 */
    public boolean isEmpty() {
        return customName == null && itemName == null && lore == null && enchantments == null
                && storedEnchantments == null
                && damage == null && !unbreakable && glider == null
                && customModelData == null && maxStackSize == null
                && !intangibleProjectile && chargedShots == null && containerContents == null && boxValues == null && boxLock == null
                && repairCost == null && glintOverride == null && potionContents == null
                && stewEffects == null && rocket == null && book == null && trim == null
                && (customData == null || customData.isEmpty());
    }

    /** 是否有已设置的 DataComponent（{@code ItemMeta} 不为空时恒 true 供诊断）。 */
    boolean hasComponents() {
        return !isEmpty();
    }

    /** {@code custom_data} 根 compound（必要时创建；PDC 写入后不为空才编码）。 */
    Nbt.CompoundTag customDataRoot(final boolean create) {
        if (customData == null && create) {
            customData = new Nbt.CompoundTag();
        }
        return customData;
    }

    // ==================================================================
    //  显示名 / 物品名
    // ==================================================================

    @Override
    public boolean hasCustomName() {
        return customName != null;
    }

    @Override
    public Component customName() {
        return customName;
    }

    @Override
    public void customName(final Component component) {
        this.customName = component;
    }

    @Override
    public boolean hasDisplayName() {
        return customName != null || itemName != null;
    }

    @Override
    public Component displayName() {
        // Paper 语义：有 custom_name 用它；否则有 item_name 用它；都没有返回 null
        // （原版会用物品翻译名兜底，但本运行时没有 ItemType/i18n 数据，不编造）。
        return customName != null ? customName : itemName;
    }

    @Override
    public void displayName(final Component component) {
        this.customName = component;
    }

    @Override
    public String getDisplayName() {
        return customName == null ? null : LegacyComponentSerializer.legacySection().serialize(customName);
    }

    @Override
    public net.md_5.bungee.api.chat.BaseComponent[] getDisplayNameComponent() {
        return customName == null ? null : toBungee(customName);
    }

    @Override
    public void setDisplayName(final String name) {
        this.customName = name == null ? null : LegacyComponentSerializer.legacySection().deserialize(name);
    }

    @Override
    public void setDisplayNameComponent(final net.md_5.bungee.api.chat.BaseComponent[] components) {
        this.customName = components == null ? null : fromBungee(components);
    }

    @Override
    public boolean hasItemName() {
        return itemName != null;
    }

    @Override
    public Component itemName() {
        return itemName;
    }

    @Override
    public void itemName(final Component component) {
        this.itemName = component;
    }

    @Override
    public String getItemName() {
        return itemName == null ? null : LegacyComponentSerializer.legacySection().serialize(itemName);
    }

    @Override
    public void setItemName(final String name) {
        this.itemName = name == null ? null : LegacyComponentSerializer.legacySection().deserialize(name);
    }

    @Override
    public boolean hasLocalizedName() {
        throw nie("hasLocalizedName", "缺 i18n 语言数据源（本运行时无翻译表，不能编造本地化名）");
    }

    @Override
    public String getLocalizedName() {
        throw nie("getLocalizedName", "缺 i18n 语言数据源（本运行时无翻译表，不能编造本地化名）");
    }

    @Override
    public void setLocalizedName(final String name) {
        throw nie("setLocalizedName", "缺 i18n 语言数据源（1.13 前的 localized name 已无对应组件）");
    }

    // ==================================================================
    //  Lore
    // ==================================================================

    @Override
    public boolean hasLore() {
        return lore != null && !lore.isEmpty();
    }

    @Override
    public List<Component> lore() {
        return lore == null ? null : Collections.unmodifiableList(lore);
    }

    @Override
    public void lore(final List<? extends Component> lines) {
        if (lines == null || lines.isEmpty()) {
            this.lore = null;
        } else {
            this.lore = new ArrayList<>(lines);
        }
    }

    @Override
    public List<String> getLore() {
        if (lore == null) {
            return null;
        }
        final List<String> result = new ArrayList<>(lore.size());
        for (final Component line : lore) {
            result.add(LegacyComponentSerializer.legacySection().serialize(line));
        }
        return result;
    }

    @Override
    public void setLore(final List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            this.lore = null;
            return;
        }
        final List<Component> converted = new ArrayList<>(lines.size());
        for (final String line : lines) {
            converted.add(LegacyComponentSerializer.legacySection().deserialize(line));
        }
        this.lore = converted;
    }

    @Override
    public List<net.md_5.bungee.api.chat.BaseComponent[]> getLoreComponents() {
        if (lore == null) {
            return null;
        }
        final List<net.md_5.bungee.api.chat.BaseComponent[]> result = new ArrayList<>(lore.size());
        for (final Component line : lore) {
            result.add(toBungee(line));
        }
        return result;
    }

    @Override
    public void setLoreComponents(final List<net.md_5.bungee.api.chat.BaseComponent[]> lines) {
        if (lines == null || lines.isEmpty()) {
            this.lore = null;
            return;
        }
        final List<Component> converted = new ArrayList<>(lines.size());
        for (final net.md_5.bungee.api.chat.BaseComponent[] line : lines) {
            converted.add(fromBungee(line));
        }
        this.lore = converted;
    }

    // ==================================================================
    //  Custom Model Data
    // ==================================================================

    @Override
    public boolean hasCustomModelData() {
        return customModelData != null;
    }

    @Override
    public int getCustomModelData() {
        if (customModelData == null) {
            throw new IllegalStateException(
                    "CustomModelData 未设置（真实语义：未设置时读取抛异常，不返回编造值 0）");
        }
        return customModelData;
    }

    @Override
    public org.bukkit.inventory.meta.components.CustomModelDataComponent getCustomModelDataComponent() {
        throw nie("getCustomModelDataComponent",
                "缺 io.papermc.paper.datacomponent.item.CustomModelData 对象承载"
                        + "（本运行时支持 legacy int，见 setCustomModelData(int)；"
                        + "flags/strings/colors 列表需要 Paper CustomModelData 接口实现）");
    }

    @Override
    public void setCustomModelData(final Integer value) {
        this.customModelData = value;
    }

    @Override
    public boolean hasCustomModelDataComponent() {
        return customModelData != null;
    }

    @Override
    public void setCustomModelDataComponent(
            final org.bukkit.inventory.meta.components.CustomModelDataComponent component) {
        throw nie("setCustomModelDataComponent",
                "缺 io.papermc.paper.datacomponent.item.CustomModelData 对象承载"
                        + "（本运行时支持 legacy int，见 setCustomModelData(int)）");
    }

    // ==================================================================
    //  附魔
    // ==================================================================

    @Override
    public boolean hasEnchants() {
        return enchantments != null && !enchantments.isEmpty();
    }

    @Override
    public boolean hasEnchant(final Enchantment enchantment) {
        return enchantments != null && enchantments.containsKey(enchantment);
    }

    @Override
    public int getEnchantLevel(final Enchantment enchantment) {
        if (enchantments == null) {
            return 0;
        }
        final Integer level = enchantments.get(enchantment);
        return level == null ? 0 : level;
    }

    @Override
    public Map<Enchantment, Integer> getEnchants() {
        if (enchantments == null || enchantments.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(enchantments));
    }

    @Override
    public boolean addEnchant(final Enchantment enchantment, final int level,
            final boolean ignoreLevelRestriction) {
        if (enchantment == null) {
            throw new IllegalArgumentException("enchantment == null");
        }
        if (level < 1) {
            return false;
        }
        if (!ignoreLevelRestriction && level > enchantment.getMaxLevel()) {
            return false;
        }
        if (enchantments == null) {
            enchantments = new TreeMap<>(EnchantmentOrder.INSTANCE);
        }
        enchantments.put(enchantment, level);
        return true;
    }

    @Override
    public boolean removeEnchant(final Enchantment enchantment) {
        if (enchantments == null) {
            return false;
        }
        return enchantments.remove(enchantment) != null;
    }

    @Override
    public void removeEnchantments() {
        this.enchantments = null;
    }

    @Override
    public boolean hasConflictingEnchant(final Enchantment enchantment) {
        java.util.Objects.requireNonNull(enchantment, "enchantment");
        return hasEnchants() && enchantments.keySet().stream()
                .anyMatch(other -> other.conflictsWith(enchantment));
    }

    @Override
    public boolean hasEnchantable() {
        throw nie("hasEnchantable", "缺 enchantable 组件（1.21.11 的 minecraft:enchantable 未实现）");
    }

    @Override
    public int getEnchantable() {
        throw nie("getEnchantable", "缺 enchantable 组件（1.21.11 的 minecraft:enchantable 未实现）");
    }

    @Override
    public void setEnchantable(final Integer value) {
        throw nie("setEnchantable", "缺 enchantable 组件（1.21.11 的 minecraft:enchantable 未实现）");
    }

    // ==================================================================
    //  物品旗帜 / tooltip（诚实 UOE：tooltip_display 组件不在本次实现范围）
    // ==================================================================

    @Override
    public void addItemFlags(final org.bukkit.inventory.ItemFlag... flags) {
        throw nie("addItemFlags", "缺 tooltip_display 组件编码（1.21.11 的 ItemFlag 映射到该组件）");
    }

    @Override
    public void removeItemFlags(final org.bukkit.inventory.ItemFlag... flags) {
        throw nie("removeItemFlags", "缺 tooltip_display 组件编码（1.21.11 的 ItemFlag 映射到该组件）");
    }

    /** 真值：没有设置任何 tooltip_display 组件 → flags 恒为空集（不是占位）。 */
    @Override
    public Set<org.bukkit.inventory.ItemFlag> getItemFlags() {
        return Collections.emptySet();
    }

    /** 真值：同上，没有隐藏的 flag。 */
    @Override
    public boolean hasItemFlag(final org.bukkit.inventory.ItemFlag flag) {
        return false;
    }

    @Override
    public boolean isHideTooltip() {
        throw nie("isHideTooltip", "缺 tooltip_display 组件的 hide_tooltip 字段编码");
    }

    @Override
    public void setHideTooltip(final boolean hide) {
        throw nie("setHideTooltip", "缺 tooltip_display 组件的 hide_tooltip 字段编码");
    }

    @Override
    public boolean hasTooltipStyle() {
        throw nie("hasTooltipStyle", "缺 tooltip_style 组件（1.21.11 的 minecraft:tooltip_style 未实现）");
    }

    @Override
    public org.bukkit.NamespacedKey getTooltipStyle() {
        throw nie("getTooltipStyle", "缺 tooltip_style 组件（1.21.11 的 minecraft:tooltip_style 未实现）");
    }

    @Override
    public void setTooltipStyle(final org.bukkit.NamespacedKey style) {
        throw nie("setTooltipStyle", "缺 tooltip_style 组件（1.21.11 的 minecraft:tooltip_style 未实现）");
    }

    @Override
    public boolean hasItemModel() {
        throw nie("hasItemModel", "缺 item_model 组件编码（1.21.11 的 minecraft:item_model 未实现）");
    }

    @Override
    public org.bukkit.NamespacedKey getItemModel() {
        throw nie("getItemModel", "缺 item_model 组件编码（1.21.11 的 minecraft:item_model 未实现）");
    }

    @Override
    public void setItemModel(final org.bukkit.NamespacedKey model) {
        throw nie("setItemModel", "缺 item_model 组件编码（1.21.11 的 minecraft:item_model 未实现）");
    }

    // ==================================================================
    //  不可破坏 / 光效 / 滑翔 / 抗性
    // ==================================================================

    @Override
    public boolean isUnbreakable() {
        return unbreakable;
    }

    @Override
    public void setUnbreakable(final boolean value) {
        this.unbreakable = value;
    }

    @Override
    public boolean hasEnchantmentGlintOverride() {
        return glintOverride != null;
    }

    @Override
    public Boolean getEnchantmentGlintOverride() {
        return glintOverride;
    }

    @Override
    public void setEnchantmentGlintOverride(final Boolean value) {
        this.glintOverride = value;
    }

    @Override
    public boolean isGlider() {
        return Boolean.TRUE.equals(glider);
    }

    @Override
    public void setGlider(final boolean value) {
        // Bukkit edits the addition. Paper's unsetData(GLIDER) can also
        // remove a prototype component. Keep that explicit removal intact.
        if (value) glider = Boolean.TRUE;
        else if (!Boolean.FALSE.equals(glider)) glider = null;
    }

    @Override
    public boolean isFireResistant() {
        throw nie("isFireResistant", "缺 damage_resistant 组件编码（1.21 的火焰抗性为 damage_resistant）");
    }

    @Override
    public void setFireResistant(final boolean value) {
        throw nie("setFireResistant", "缺 damage_resistant 组件编码（1.21 的火焰抗性为 damage_resistant）");
    }

    @Override
    public boolean hasDamageResistant() {
        throw nie("hasDamageResistant", "缺 damage_resistant 组件编码（需要 damage type tag 数据）");
    }

    @Override
    public org.bukkit.Tag<org.bukkit.damage.DamageType> getDamageResistant() {
        throw nie("getDamageResistant", "缺 damage_resistant 组件编码（需要 damage type tag 数据）");
    }

    @Override
    public void setDamageResistant(final org.bukkit.Tag<org.bukkit.damage.DamageType> tag) {
        throw nie("setDamageResistant", "缺 damage_resistant 组件编码（需要 damage type tag 数据）");
    }

    // ==================================================================
    //  最大堆叠 / 稀有度
    // ==================================================================

    @Override
    public boolean hasMaxStackSize() {
        return maxStackSize != null;
    }

    @Override
    public int getMaxStackSize() {
        if (maxStackSize == null) {
            throw new IllegalStateException(
                    "max_stack_size 未设置（真实语义：未设置时读取抛异常，不返回编造值）");
        }
        return maxStackSize;
    }

    @Override
    public void setMaxStackSize(final Integer value) {
        if (value != null && (value < 1 || value > 99)) {
            throw new IllegalArgumentException("max_stack_size must be in [1, 99]");
        }
        this.maxStackSize = value;
    }

    @Override
    public boolean hasRarity() {
        throw nie("hasRarity", "缺 rarity 组件与 ItemRarity 数据（datapack 无 rarity 字段）");
    }

    @Override
    public org.bukkit.inventory.ItemRarity getRarity() {
        throw nie("getRarity", "缺 rarity 组件与 ItemRarity 数据（datapack 无 rarity 字段）");
    }

    @Override
    public void setRarity(final org.bukkit.inventory.ItemRarity rarity) {
        throw nie("setRarity", "缺 rarity 组件与 ItemRarity 数据（datapack 无 rarity 字段）");
    }

    // ==================================================================
    //  其它组件（诚实 UOE）
    // ==================================================================

    @Override
    public boolean hasUseRemainder() {
        throw nie("hasUseRemainder", "缺 use_remainder 组件（需要 ItemStack 组件的递归编码）");
    }

    @Override
    public ItemStack getUseRemainder() {
        throw nie("getUseRemainder", "缺 use_remainder 组件（需要 ItemStack 组件的递归编码）");
    }

    @Override
    public void setUseRemainder(final ItemStack remainder) {
        throw nie("setUseRemainder", "缺 use_remainder 组件（需要 ItemStack 组件的递归编码）");
    }

    @Override
    public boolean hasUseCooldown() {
        throw nie("hasUseCooldown", "缺 use_cooldown 组件编码");
    }

    @Override
    public org.bukkit.inventory.meta.components.UseCooldownComponent getUseCooldown() {
        throw nie("getUseCooldown", "缺 use_cooldown 组件编码");
    }

    @Override
    public void setUseCooldown(final org.bukkit.inventory.meta.components.UseCooldownComponent cooldown) {
        throw nie("setUseCooldown", "缺 use_cooldown 组件编码");
    }

    @Override
    public boolean hasFood() {
        throw nie("hasFood", "缺 food 组件编码（需要 FoodProperties 数据模型）");
    }

    @Override
    public org.bukkit.inventory.meta.components.FoodComponent getFood() {
        throw nie("getFood", "缺 food 组件编码（需要 FoodProperties 数据模型）");
    }

    @Override
    public void setFood(final org.bukkit.inventory.meta.components.FoodComponent food) {
        throw nie("setFood", "缺 food 组件编码（需要 FoodProperties 数据模型）");
    }

    @Override
    public boolean hasTool() {
        throw nie("hasTool", "缺 tool 组件编码（需要 ToolComponent 数据模型）");
    }

    @Override
    public org.bukkit.inventory.meta.components.ToolComponent getTool() {
        throw nie("getTool", "缺 tool 组件编码（需要 ToolComponent 数据模型）");
    }

    @Override
    public void setTool(final org.bukkit.inventory.meta.components.ToolComponent tool) {
        throw nie("setTool", "缺 tool 组件编码（需要 ToolComponent 数据模型）");
    }

    @Override
    public boolean hasEquippable() {
        throw nie("hasEquippable", "缺 equippable 组件编码（需要 EquippableComponent 数据模型）");
    }

    @Override
    public org.bukkit.inventory.meta.components.EquippableComponent getEquippable() {
        throw nie("getEquippable", "缺 equippable 组件编码（需要 EquippableComponent 数据模型）");
    }

    @Override
    public void setEquippable(final org.bukkit.inventory.meta.components.EquippableComponent equippable) {
        throw nie("setEquippable", "缺 equippable 组件编码（需要 EquippableComponent 数据模型）");
    }

    @Override
    public boolean hasJukeboxPlayable() {
        throw nie("hasJukeboxPlayable", "缺 jukebox_playable 组件编码（需要曲目注册表数据）");
    }

    @Override
    public org.bukkit.inventory.meta.components.JukeboxPlayableComponent getJukeboxPlayable() {
        throw nie("getJukeboxPlayable", "缺 jukebox_playable 组件编码（需要曲目注册表数据）");
    }

    @Override
    public void setJukeboxPlayable(final org.bukkit.inventory.meta.components.JukeboxPlayableComponent playable) {
        throw nie("setJukeboxPlayable", "缺 jukebox_playable 组件编码（需要曲目注册表数据）");
    }

    @Override
    public boolean hasAttributeModifiers() {
        throw nie("hasAttributeModifiers",
                "缺 attribute_modifiers 组件编码（需要 Attribute 注册表与 AttributeModifier 数据模型）");
    }

    @Override
    public com.google.common.collect.Multimap<org.bukkit.attribute.Attribute,
            org.bukkit.attribute.AttributeModifier> getAttributeModifiers() {
        throw nie("getAttributeModifiers",
                "缺 attribute_modifiers 组件编码（需要 Attribute 注册表与 AttributeModifier 数据模型）");
    }

    @Override
    public com.google.common.collect.Multimap<org.bukkit.attribute.Attribute,
            org.bukkit.attribute.AttributeModifier> getAttributeModifiers(
            final org.bukkit.inventory.EquipmentSlot slot) {
        throw nie("getAttributeModifiers(EquipmentSlot)",
                "缺 attribute_modifiers 组件编码（需要 Attribute 注册表与 AttributeModifier 数据模型）");
    }

    @Override
    public java.util.Collection<org.bukkit.attribute.AttributeModifier> getAttributeModifiers(
            final org.bukkit.attribute.Attribute attribute) {
        throw nie("getAttributeModifiers(Attribute)",
                "缺 attribute_modifiers 组件编码（需要 Attribute 注册表与 AttributeModifier 数据模型）");
    }

    @Override
    public boolean addAttributeModifier(final org.bukkit.attribute.Attribute attribute,
            final org.bukkit.attribute.AttributeModifier modifier) {
        throw nie("addAttributeModifier",
                "缺 attribute_modifiers 组件编码（需要 Attribute 注册表与 AttributeModifier 数据模型）");
    }

    @Override
    public void setAttributeModifiers(final com.google.common.collect.Multimap<org.bukkit.attribute.Attribute,
            org.bukkit.attribute.AttributeModifier> modifiers) {
        throw nie("setAttributeModifiers",
                "缺 attribute_modifiers 组件编码（需要 Attribute 注册表与 AttributeModifier 数据模型）");
    }

    @Override
    public boolean removeAttributeModifier(final org.bukkit.attribute.Attribute attribute) {
        throw nie("removeAttributeModifier(Attribute)",
                "缺 attribute_modifiers 组件编码（需要 Attribute 注册表与 AttributeModifier 数据模型）");
    }

    @Override
    public boolean removeAttributeModifier(final org.bukkit.inventory.EquipmentSlot slot) {
        throw nie("removeAttributeModifier(EquipmentSlot)",
                "缺 attribute_modifiers 组件编码（需要 Attribute 注册表与 AttributeModifier 数据模型）");
    }

    @Override
    public boolean removeAttributeModifier(final org.bukkit.attribute.Attribute attribute,
            final org.bukkit.attribute.AttributeModifier modifier) {
        throw nie("removeAttributeModifier(Attribute,AttributeModifier)",
                "缺 attribute_modifiers 组件编码（需要 Attribute 注册表与 AttributeModifier 数据模型）");
    }

    @Override
    public Set<org.bukkit.Material> getCanDestroy() {
        throw nie("getCanDestroy", "缺 can_break 组件编码（需要 AdventureModePredicate 数据模型）");
    }

    @Override
    public void setCanDestroy(final Set<org.bukkit.Material> materials) {
        throw nie("setCanDestroy", "缺 can_break 组件编码（需要 AdventureModePredicate 数据模型）");
    }

    @Override
    public Set<org.bukkit.Material> getCanPlaceOn() {
        throw nie("getCanPlaceOn", "缺 can_place_on 组件编码（需要 AdventureModePredicate 数据模型）");
    }

    @Override
    public void setCanPlaceOn(final Set<org.bukkit.Material> materials) {
        throw nie("setCanPlaceOn", "缺 can_place_on 组件编码（需要 AdventureModePredicate 数据模型）");
    }

    @Override
    public Set<com.destroystokyo.paper.Namespaced> getDestroyableKeys() {
        throw nie("getDestroyableKeys", "缺 can_break 组件编码（需要 AdventureModePredicate 数据模型）");
    }

    @Override
    public void setDestroyableKeys(final java.util.Collection<com.destroystokyo.paper.Namespaced> keys) {
        throw nie("setDestroyableKeys", "缺 can_break 组件编码（需要 AdventureModePredicate 数据模型）");
    }

    @Override
    public Set<com.destroystokyo.paper.Namespaced> getPlaceableKeys() {
        throw nie("getPlaceableKeys", "缺 can_place_on 组件编码（需要 AdventureModePredicate 数据模型）");
    }

    @Override
    public void setPlaceableKeys(final java.util.Collection<com.destroystokyo.paper.Namespaced> keys) {
        throw nie("setPlaceableKeys", "缺 can_place_on 组件编码（需要 AdventureModePredicate 数据模型）");
    }

    @Override
    public boolean hasPlaceableKeys() {
        throw nie("hasPlaceableKeys", "缺 can_place_on 组件编码（需要 AdventureModePredicate 数据模型）");
    }

    @Override
    public boolean hasDestroyableKeys() {
        throw nie("hasDestroyableKeys", "缺 can_break 组件编码（需要 AdventureModePredicate 数据模型）");
    }

    // ==================================================================
    //  诊断字符串（真实 SNBT 形态，供 ItemMeta#getAsString）
    // ==================================================================

    @Override
    public String getAsString() {
        return ItemComponentCodec.snbt(this);
    }

    @Override
    public String getAsComponentString() {
        return ItemComponentCodec.snbt(this);
    }

    @Override
    public org.bukkit.inventory.meta.tags.CustomItemTagContainer getCustomTagContainer() {
        throw nie("getCustomTagContainer",
                "缺 legacy CustomItemTagContainer 适配器（1.13 前的 ItemTagType 体系已废弃；"
                        + "现代等价物是 getPersistentDataContainer / custom_data 组件）");
    }

    @Override
    public void setVersion(final int version) {
        // legacy 数据版本：只保存（NBT 序列化未实现，版本不参与 DataComponent 线缆编码）。
        this.version = version;
    }

    // ==================================================================
    //  Damageable / Repairable
    // ==================================================================

    @Override
    public boolean hasDamage() {
        return damage != null && damage > 0;
    }

    @Override
    public int getDamage() {
        return damage == null ? 0 : damage;
    }

    @Override
    public void setDamage(final int value) {
        this.damage = value;
    }

    @Override
    public boolean hasDamageValue() {
        return damage != null;
    }

    @Override
    public void resetDamage() {
        this.damage = null;
    }

    @Override
    public boolean hasMaxDamage() {
        throw nie("hasMaxDamage", "缺 max_damage 组件（需要物品耐久上限数据；本运行时只存 damage）");
    }

    @Override
    public int getMaxDamage() {
        throw nie("getMaxDamage", "缺 max_damage 组件（需要物品耐久上限数据；本运行时只存 damage）");
    }

    @Override
    public void setMaxDamage(final Integer value) {
        throw nie("setMaxDamage", "缺 max_damage 组件（需要物品耐久上限数据；本运行时只存 damage）");
    }

    @Override
    public boolean hasRepairCost() {
        return repairCost != null;
    }

    @Override
    public int getRepairCost() {
        return repairCost == null ? 0 : repairCost;
    }

    @Override
    public void setRepairCost(final int value) {
        this.repairCost = value;
    }

    // ==================================================================
    //  PersistentDataContainer（custom_data 组件）
    // ==================================================================

    @Override
    public PersistentDataContainer getPersistentDataContainer() {
        if (persistentDataContainer == null) {
            final Nbt.CompoundTag data = customDataRoot(true);
            final Nbt.Tag previous = data.get(PUBLIC_VALUES);
            if (previous != null && !(previous instanceof Nbt.CompoundTag)) {
                throw new IllegalStateException("PublicBukkitValues is not a compound");
            }
            final Nbt.CompoundTag values = previous == null
                    ? new Nbt.CompoundTag() : (Nbt.CompoundTag) previous;
            persistentDataContainer = new McPersistentDataContainer(values, next -> {
                if (next.isEmpty()) data.entries().remove(PUBLIC_VALUES);
                else data.put(PUBLIC_VALUES, next);
            });
        }
        return persistentDataContainer;
    }

    // ==================================================================
    //  配置序列化 / 相等 / 克隆
    // ==================================================================

    @Override
    public Map<String, Object> serialize() {
        final Map<String, Object> result = new LinkedHashMap<>();
        if (customName != null) {
            result.put("custom-name", GsonComponentSerializer.gson().serialize(customName));
        }
        if (itemName != null) {
            result.put("item-name", GsonComponentSerializer.gson().serialize(itemName));
        }
        if (lore != null) {
            final List<String> lines = new ArrayList<>(lore.size());
            for (final Component line : lore) {
                lines.add(GsonComponentSerializer.gson().serialize(line));
            }
            result.put("lore", lines);
        }
        if (enchantments != null && !enchantments.isEmpty()) {
            final Map<String, Integer> serialized = new LinkedHashMap<>();
            for (final Map.Entry<Enchantment, Integer> entry : enchantments.entrySet()) {
                serialized.put(entry.getKey().translationKey(), entry.getValue());
            }
            result.put("enchantments", serialized);
        }
        if (storedEnchantments != null) {
            final Map<String, Integer> stored = new LinkedHashMap<>();
            storedEnchantments.forEach((key, value) -> stored.put(key.getKey().toString(), value));
            result.put("stored-enchants", stored);
        }
        if (damage != null) {
            result.put("damage", damage);
        }
        if (unbreakable) {
            result.put("unbreakable", Boolean.TRUE);
        }
        if (glider != null) result.put("glider", glider);
        if (intangibleProjectile) result.put("intangible-projectile", Boolean.TRUE);
        if (chargedShots != null) result.put("charged-projectiles", chargedShots.projectiles());
        if (containerContents != null) result.put("container", containerContents.contents());
        if (book != null) result.put("book-content", Nbt.toBytes(book.disk()));
        if (boxValues != null) result.put("block-entity-data", Nbt.toBytes(boxValues.disk()));
        if (boxLock != null) result.put("block-lock", Nbt.toBytes(boxLock.disk()));
        if (customModelData != null) {
            result.put("custom-model-data", customModelData);
        }
        if (maxStackSize != null) {
            result.put("max-stack-size", maxStackSize);
        }
        if (repairCost != null) {
            result.put("repair-cost", repairCost);
        }
        if (glintOverride != null) {
            result.put("enchantment-glint-override", glintOverride);
        }
        if (customData != null && !customData.isEmpty()) {
            result.put("custom-data", Nbt.toBytes(customData));
            result.put("custom-data-version", 1);
        }
        return result;
    }

    /** 与另一 meta 比较（只比较已实现组件的真实语义；未实现的组件两边都不存在）。 */
    public boolean deepEquals(final ItemMetaImpl other) {
        if (this == other) {
            return true;
        }
        if (other == null) {
            return false;
        }
        return componentsEqual(customName, other.customName)
                && componentsEqual(itemName, other.itemName)
                && componentsEqual(loreComponentList(), other.loreComponentList())
                && enchantmentsEqual(other)
                && java.util.Objects.equals(storedEnchantments, other.storedEnchantments)
                && java.util.Objects.equals(damage, other.damage)
                && unbreakable == other.unbreakable
                && java.util.Objects.equals(glider, other.glider)
                && java.util.Objects.equals(customModelData, other.customModelData)
                && java.util.Objects.equals(maxStackSize, other.maxStackSize)
                && java.util.Objects.equals(repairCost, other.repairCost)
                && java.util.Objects.equals(glintOverride, other.glintOverride)
                && intangibleProjectile == other.intangibleProjectile
                && java.util.Objects.equals(chargedShots, other.chargedShots)
                && java.util.Objects.equals(containerContents, other.containerContents)
                && java.util.Objects.equals(boxValues, other.boxValues)
                && java.util.Objects.equals(boxLock, other.boxLock)
                && java.util.Objects.equals(potionContents, other.potionContents)
                && java.util.Objects.equals(stewEffects, other.stewEffects)
                && java.util.Objects.equals(book, other.book)
                && java.util.Objects.equals(rocket, other.rocket)
                && java.util.Objects.equals(trim, other.trim)
                && compoundEqual(customData, other.customData);
    }

    private boolean enchantmentsEqual(final ItemMetaImpl other) {
        if (enchantments == null || enchantments.isEmpty()) {
            return other.enchantments == null || other.enchantments.isEmpty();
        }
        if (other.enchantments == null) {
            return false;
        }
        return enchantments.equals(other.enchantments);
    }

    private List<Component> loreComponentList() {
        return lore == null ? Collections.emptyList() : lore;
    }

    private static boolean componentsEqual(final Component a, final Component b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return GsonComponentSerializer.gson().serialize(a)
                .equals(GsonComponentSerializer.gson().serialize(b));
    }

    private static boolean componentsEqual(final List<Component> a, final List<Component> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); ++i) {
            if (!componentsEqual(a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean compoundEqual(final Nbt.CompoundTag a, final Nbt.CompoundTag b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return java.util.Arrays.equals(Nbt.toBytes(a), Nbt.toBytes(b));
    }

    /** 相等（不含 PDC 以外未比较字段的假值，见 {@link #deepEquals}）。 */
    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof ItemMetaImpl)) {
            return false;
        }
        return deepEquals((ItemMetaImpl) obj);
    }

    @Override
    public int hashCode() {
        int hash = 17;
        hash = 31 * hash + (customName == null ? 0 : GsonComponentSerializer.gson().serialize(customName).hashCode());
        hash = 31 * hash + (lore == null ? 0 : lore.hashCode());
        hash = 31 * hash + (enchantments == null ? 0 : enchantments.hashCode());
        hash = 31 * hash + java.util.Objects.hashCode(storedEnchantments);
        hash = 31 * hash + (intangibleProjectile ? 1 : 0);
        hash = 31 * hash + java.util.Objects.hashCode(chargedShots);
        hash = 31 * hash + java.util.Objects.hashCode(containerContents);
        hash = 31 * hash + java.util.Objects.hashCode(boxValues);
        hash = 31 * hash + java.util.Objects.hashCode(boxLock);
        hash = 31 * hash + java.util.Objects.hashCode(potionContents);
        hash = 31 * hash + java.util.Objects.hashCode(stewEffects);
        if (book != null) hash = 31 * hash + book.hashCode();
        if (rocket != null) hash = 31 * hash + rocket.hashCode();
        hash = 31 * hash + java.util.Objects.hashCode(trim);
        hash = 31 * hash + (damage == null ? 0 : damage);
        hash = 31 * hash + (unbreakable ? 1 : 0);
        hash = 31 * hash + java.util.Objects.hashCode(glider);
        hash = 31 * hash + (customModelData == null ? 0 : customModelData);
        return hash;
    }

    @Override
    public ItemMetaImpl clone() {
        return copy();
    }

    // ==================================================================
    //  工具
    // ==================================================================

    private static net.md_5.bungee.api.chat.BaseComponent[] toBungee(final Component component) {
        final String json = GsonComponentSerializer.gson().serialize(component);
        return net.md_5.bungee.chat.ComponentSerializer.parse(json);
    }

    private static Component fromBungee(final net.md_5.bungee.api.chat.BaseComponent[] components) {
        final String json = net.md_5.bungee.chat.ComponentSerializer.toString(components);
        return GsonComponentSerializer.gson().deserialize(json);
    }

    private static UnsupportedOperationException nie(final String method, final String missing) {
        return new UnsupportedOperationException(
                "not implemented: ItemMeta." + method + "（缺 " + missing + "）");
    }

    /** 附魔排序（真实线缆 id 升序 → 确定性字节）。 */
    static final class EnchantmentOrder implements java.util.Comparator<Enchantment> {
        static final EnchantmentOrder INSTANCE = new EnchantmentOrder();

        @Override
        public int compare(final Enchantment a, final Enchantment b) {
            return Integer.compare(a.networkId(), b.networkId());
        }
    }

    // ==================================================================
    //  运行期 DataComponent 访问器（跨包：org.bukkit.inventory.ItemStack）
    //
    //  为什么需要：ItemMetaImpl 的组件字段是包内可见（编码器直接读写以保证零拷贝），
    //  ItemStack 在 org.bukkit.inventory 包；用「真实线缆 id」为键的窄接口避免把
    //  字段暴露成 public 可变字段（防止绕过语义）。
    // ==================================================================

    /**
     * 读取某真实线缆 id 对应的组件值。
     *
     * @param id 真实 {@code BuiltInRegistries.DATA_COMPONENT_TYPE} id
     * @return 组件值（Component/Integer/Boolean/List/Map/Compound）；不存在返回 null
     */
    public Object runtimeDataComponent(final int id) {
        switch (id) {
            case 0:
                return customData;
            case 1:
                return maxStackSize;
            case 3:
                return damage;
            case 4:
                return unbreakable ? Boolean.TRUE : null;
            case ItemComponentCodec.GLIDER:
                return glider;
            case 6:
                return customName;
            case 9:
                return itemName;
            case 11:
                return lore;
            case ItemComponentCodec.STORED_ENCHANTMENTS:
                return storedEnchantments;
            case 13:
                return enchantments;
            case 17:
                return customModelData;
            case 19:
                return repairCost;
            case 21:
                return glintOverride;
            case ItemComponentCodec.INTANGIBLE_PROJECTILE:
                return intangibleProjectile ? Boolean.TRUE : null;
            case ItemComponentCodec.CHARGED_PROJECTILES:
                return chargedShots;
            case ItemComponentCodec.CONTAINER:
                return containerContents;
            case ItemComponentCodec.POTION_CONTENTS:
                return potionContents;
            case ItemComponentCodec.SUSPICIOUS_STEW_EFFECTS:
                return stewEffects;
            case ItemComponentCodec.WRITABLE_BOOK_CONTENT:
                return book instanceof BookContents.Draft ? book : null;
            case ItemComponentCodec.WRITTEN_BOOK_CONTENT:
                return book instanceof BookContents.Signed ? book : null;
            case ItemComponentCodec.FIREWORKS:
                return rocket;
            default:
                return null;
        }
    }

    /** Does the patch mention this component (including a glider removal)? */
    public boolean runtimeHasComponent(final int id) {
        return runtimeDataComponent(id) != null;
    }

    /**
     * 写入/清除某真实线缆 id 的组件（{@code null} = 清除）。
     *
     * @throws IllegalArgumentException 值类型不符（不静默接受假值）
     */
    public void runtimeSetDataComponent(final int id, final Object value) {
        switch (id) {
            case 0:
                if (value != null && !(value instanceof Nbt.CompoundTag)) {
                    throw new IllegalArgumentException("custom_data 需要 Nbt.CompoundTag: " + value.getClass());
                }
                persistentDataContainer = null;
                customData = (Nbt.CompoundTag) value;
                break;
            case 1:
                setMaxStackSize(castInt(id, value));
                break;
            case 3:
                damage = castInt(id, value);
                break;
            case 4:
                unbreakable = Boolean.TRUE.equals(value);
                break;
            case ItemComponentCodec.GLIDER:
                if (value != null && !(value instanceof Boolean)) throw new IllegalArgumentException("glider requires Boolean");
                glider = (Boolean) value;
                break;
            case 6:
                customName = castComponent(id, value);
                break;
            case 9:
                itemName = castComponent(id, value);
                break;
            case 11:
                lore = (value == null) ? null : new ArrayList<>(castComponentList(id, value));
                break;
            case ItemComponentCodec.STORED_ENCHANTMENTS:
                if (value == null) {
                    storedEnchantments = null;
                } else {
                    final var stored = new TreeMap<Enchantment, Integer>(EnchantmentOrder.INSTANCE);
                    stored.putAll(castEnchantMap(id, value));
                    storedEnchantments = stored.isEmpty() ? null : stored;
                }
                break;
            case 13:
                enchantments = (value == null) ? null : new TreeMap<>(EnchantmentOrder.INSTANCE);
                if (value != null) {
                    enchantments.putAll(castEnchantMap(id, value));
                }
                break;
            case 17:
                customModelData = castInt(id, value);
                break;
            case 19:
                repairCost = castInt(id, value);
                break;
            case 21:
                if (value != null && !(value instanceof Boolean)) {
                    throw new IllegalArgumentException("enchantment_glint_override 需要 Boolean: " + value.getClass());
                }
                glintOverride = (Boolean) value;
                break;
            case ItemComponentCodec.SUSPICIOUS_STEW_EFFECTS:
                if (value == null || value instanceof StewEffects) {
                    stewEffects = (StewEffects) value;
                } else if (value instanceof io.papermc.paper.datacomponent.item.SuspiciousStewEffects effects) {
                    stewEffects = new StewEffects(effects.effects());
                } else {
                    throw new IllegalArgumentException("unsupported stew effects");
                }
                break;
            case ItemComponentCodec.WRITABLE_BOOK_CONTENT:
            case ItemComponentCodec.WRITTEN_BOOK_CONTENT:
                if (value == null) {
                    if (runtimeDataComponent(id) != null) book = null;
                    break;
                }
                boolean signed = id == ItemComponentCodec.WRITTEN_BOOK_CONTENT;
                if (!(this instanceof BookMetaImpl target) || signed != target.signed)
                    throw new IllegalArgumentException("Book content does not match material");
                book = signed
                        ? BookContents.signed((io.papermc.paper.datacomponent.item.WrittenBookContent)value)
                        : BookContents.draft((io.papermc.paper.datacomponent.item.WritableBookContent)value);
                break;
            case ItemComponentCodec.FIREWORKS:
                if (value == null || value instanceof RocketFlight) rocket = (RocketFlight) value;
                else if (value instanceof io.papermc.paper.datacomponent.item.Fireworks fireworks)
                    rocket = RocketFlight.of(fireworks.effects(), fireworks.flightDuration());
                else throw new IllegalArgumentException("Expected a fireworks component");
                break;
            case ItemComponentCodec.TRIM:
                if (value == null) {
                    trim = null;
                } else if (value instanceof ArmorTrimValue) {
                    trim = (ArmorTrimValue) value;
                } else {
                    throw new IllegalArgumentException(
                            "trim 需要 ArmorTrimValue: " + value.getClass());
                }
                break;
            case ItemComponentCodec.INTANGIBLE_PROJECTILE:
                intangibleProjectile = Boolean.TRUE.equals(value);
                break;
            case ItemComponentCodec.CONTAINER:
                if (value == null || value instanceof ContainerContents) containerContents = (ContainerContents) value;
                else if (value instanceof io.papermc.paper.datacomponent.item.ItemContainerContents contents)
                    containerContents = ContainerContents.of(contents.contents());
                else throw new IllegalArgumentException("unsupported container contents");
                break;
            case ItemComponentCodec.CHARGED_PROJECTILES:
                if (value == null || value instanceof ChargedShots) chargedShots = (ChargedShots) value;
                else if (value instanceof io.papermc.paper.datacomponent.item.ChargedProjectiles shots)
                    chargedShots = new ChargedShots(shots.projectiles());
                else throw new IllegalArgumentException("unsupported charged projectiles");
                break;
            case ItemComponentCodec.POTION_CONTENTS:
                if (value == null) {
                    potionContents = null;
                } else if (value instanceof io.papermc.paper.datacomponent.item.PotionContents p
                        && p.customColor() == null && p.customName() == null && p.customEffects().isEmpty()) {
                    potionContents = new BasePotionContents(p.potion());
                } else {
                    throw new IllegalArgumentException("unsupported potion contents");
                }
                break;
            default:
                throw new IllegalArgumentException("未实现的组件 id=" + id + "（不能写入假值）");
        }
    }

    private static Integer castInt(final int id, final Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Integer)) {
            throw new IllegalArgumentException("组件 id=" + id + " 需要 Integer: " + value.getClass());
        }
        return (Integer) value;
    }

    private static Component castComponent(final int id, final Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Component)) {
            throw new IllegalArgumentException("组件 id=" + id + " 需要 Component: " + value.getClass());
        }
        return (Component) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Component> castComponentList(final int id, final Object value) {
        final List<Component> lines = new ArrayList<>();
        for (final Object element : (List<Object>) value) {
            if (!(element instanceof Component)) {
                throw new IllegalArgumentException("组件 id=" + id + " 列表元素需要 Component: "
                        + element.getClass());
            }
            lines.add((Component) element);
        }
        return lines;
    }

    public io.papermc.paper.datacomponent.item.ItemEnchantments runtimeEnchantments(final int id) {
        final var values = id == ItemComponentCodec.STORED_ENCHANTMENTS ? storedEnchantments : enchantments;
        return io.papermc.paper.datacomponent.item.ItemEnchantments.itemEnchantments(
                values == null ? Map.of() : values);
    }

    private static Map<Enchantment, Integer> castEnchantMap(final int id, final Object value) {
        final Map<Enchantment, Integer> map = new java.util.LinkedHashMap<>();
        final Object raw = value instanceof io.papermc.paper.datacomponent.item.ItemEnchantments view
                ? view.enchantments() : value;
        if (!(raw instanceof Map<?, ?> values)) throw new IllegalArgumentException("Expected enchantment map");
        for (final Map.Entry<?, ?> entry : values.entrySet()) {
            if (!(entry.getKey() instanceof Enchantment) || !(entry.getValue() instanceof Integer)) {
                throw new IllegalArgumentException("组件 id=" + id + " 需要 Map<Enchantment,Integer>");
            }
            final int level = (Integer) entry.getValue();
            if (level < 1 || level > 255) throw new IllegalArgumentException("Invalid enchantment level " + level);
            map.put((Enchantment) entry.getKey(), level);
        }
        return map;
    }

    /** Old runtime maps serialized a flat compound of namespaced PDC keys.
     * Only migrate those maps. Arbitrary native custom_data fields must stay untouched. */
    public void restoreSerializedCustomData(final byte[] bytes, final boolean legacyMap) {
        final Nbt.Tag decoded = Nbt.fromBoundedBytes(bytes, false, 2 * 1024 * 1024, 64, 131072);
        if (!(decoded instanceof Nbt.CompoundTag component)) {
            throw new IllegalArgumentException("Expected a compound custom_data component");
        }
        if (legacyMap && !component.isEmpty()
                && component.entries().keySet().stream().allMatch(ItemMetaImpl::isDataKey)) {
            runtimeSetDataComponent(0, new Nbt.CompoundTag().put(PUBLIC_VALUES, component));
        } else {
            runtimeSetDataComponent(0, component);
        }
    }

    private static boolean isDataKey(final String key) {
        try {
            final var parsed = org.bukkit.NamespacedKey.fromString(key);
            return parsed != null && parsed.toString().equals(key);
        } catch (final IllegalArgumentException ignored) {
            return false;
        }
    }

    /** custom_data 根 compound（网络同步/诊断解码用）。 */
    public Nbt.CompoundTag runtimeCustomData() {
        return customData;
    }
}
