package org.bukkit.inventory.meta;

/**
 * 物品元数据接口（真实 Paper 1.21.11 签名，二进制兼容）。
 *
 * <p><b>实现类</b>：{@code com.mcchajian.rt.inventory.ItemMetaImpl}，存储模型是本运行时
 * 的 ItemStack DataComponent 补丁（{@code custom_name / item_name / lore / enchantments /
 * damage / unbreakable / custom_model_data / custom_data / max_stack_size}）。
 *
 * <p><b>语义</b>与 CraftMetaItem 一致：{@code ItemStack#getItemMeta()} 返回<b>副本</b>，
 * 修改后必须 {@code setItemMeta} 才写回物品（Paper 文档语义）。
 *
 * <p><b>诚实未实现（UOE 写明缺什么）</b>：物品旗帜/隐藏 tooltip（tooltip_display 组件）、
 * 属性修饰符、食物/工具/可装备/唱片机/使用冷却等组件、can_break/can_place_on、
 * legacy CustomItemTagContainer、i18n 本地化名。
 */

public interface ItemMeta extends java.lang.Cloneable, org.bukkit.configuration.serialization.ConfigurationSerializable, org.bukkit.persistence.PersistentDataHolder {
    boolean hasCustomName();
    net.kyori.adventure.text.Component customName();
    void customName(net.kyori.adventure.text.Component p0);
    boolean hasDisplayName();
    net.kyori.adventure.text.Component displayName();
    void displayName(net.kyori.adventure.text.Component p0);
    java.lang.String getDisplayName();
    net.md_5.bungee.api.chat.BaseComponent[] getDisplayNameComponent();
    void setDisplayName(java.lang.String p0);
    void setDisplayNameComponent(net.md_5.bungee.api.chat.BaseComponent[] p0);
    boolean hasItemName();
    net.kyori.adventure.text.Component itemName();
    void itemName(net.kyori.adventure.text.Component p0);
    java.lang.String getItemName();
    void setItemName(java.lang.String p0);
    boolean hasLocalizedName();
    java.lang.String getLocalizedName();
    void setLocalizedName(java.lang.String p0);
    boolean hasLore();
    java.util.List<net.kyori.adventure.text.Component> lore();
    void lore(java.util.List<? extends net.kyori.adventure.text.Component> p0);
    java.util.List<java.lang.String> getLore();
    java.util.List<net.md_5.bungee.api.chat.BaseComponent[]> getLoreComponents();
    void setLore(java.util.List<java.lang.String> p0);
    void setLoreComponents(java.util.List<net.md_5.bungee.api.chat.BaseComponent[]> p0);
    boolean hasCustomModelData();
    int getCustomModelData();
    org.bukkit.inventory.meta.components.CustomModelDataComponent getCustomModelDataComponent();
    void setCustomModelData(java.lang.Integer p0);
    boolean hasCustomModelDataComponent();
    void setCustomModelDataComponent(org.bukkit.inventory.meta.components.CustomModelDataComponent p0);
    boolean hasEnchantable();
    int getEnchantable();
    void setEnchantable(java.lang.Integer p0);
    boolean hasEnchants();
    boolean hasEnchant(org.bukkit.enchantments.Enchantment p0);
    int getEnchantLevel(org.bukkit.enchantments.Enchantment p0);
    java.util.Map<org.bukkit.enchantments.Enchantment, java.lang.Integer> getEnchants();
    boolean addEnchant(org.bukkit.enchantments.Enchantment p0, int p1, boolean p2);
    boolean removeEnchant(org.bukkit.enchantments.Enchantment p0);
    void removeEnchantments();
    boolean hasConflictingEnchant(org.bukkit.enchantments.Enchantment p0);
    void addItemFlags(org.bukkit.inventory.ItemFlag[] p0);
    void removeItemFlags(org.bukkit.inventory.ItemFlag[] p0);
    java.util.Set<org.bukkit.inventory.ItemFlag> getItemFlags();
    boolean hasItemFlag(org.bukkit.inventory.ItemFlag p0);
    boolean isHideTooltip();
    void setHideTooltip(boolean p0);
    boolean hasTooltipStyle();
    org.bukkit.NamespacedKey getTooltipStyle();
    void setTooltipStyle(org.bukkit.NamespacedKey p0);
    boolean hasItemModel();
    org.bukkit.NamespacedKey getItemModel();
    void setItemModel(org.bukkit.NamespacedKey p0);
    boolean isUnbreakable();
    void setUnbreakable(boolean p0);
    boolean hasEnchantmentGlintOverride();
    java.lang.Boolean getEnchantmentGlintOverride();
    void setEnchantmentGlintOverride(java.lang.Boolean p0);
    boolean isGlider();
    void setGlider(boolean p0);
    boolean isFireResistant();
    void setFireResistant(boolean p0);
    boolean hasDamageResistant();
    org.bukkit.Tag<org.bukkit.damage.DamageType> getDamageResistant();
    void setDamageResistant(org.bukkit.Tag<org.bukkit.damage.DamageType> p0);
    boolean hasMaxStackSize();
    int getMaxStackSize();
    void setMaxStackSize(java.lang.Integer p0);
    boolean hasRarity();
    org.bukkit.inventory.ItemRarity getRarity();
    void setRarity(org.bukkit.inventory.ItemRarity p0);
    boolean hasUseRemainder();
    org.bukkit.inventory.ItemStack getUseRemainder();
    void setUseRemainder(org.bukkit.inventory.ItemStack p0);
    boolean hasUseCooldown();
    org.bukkit.inventory.meta.components.UseCooldownComponent getUseCooldown();
    void setUseCooldown(org.bukkit.inventory.meta.components.UseCooldownComponent p0);
    boolean hasFood();
    org.bukkit.inventory.meta.components.FoodComponent getFood();
    void setFood(org.bukkit.inventory.meta.components.FoodComponent p0);
    boolean hasTool();
    org.bukkit.inventory.meta.components.ToolComponent getTool();
    void setTool(org.bukkit.inventory.meta.components.ToolComponent p0);
    boolean hasEquippable();
    org.bukkit.inventory.meta.components.EquippableComponent getEquippable();
    void setEquippable(org.bukkit.inventory.meta.components.EquippableComponent p0);
    boolean hasJukeboxPlayable();
    org.bukkit.inventory.meta.components.JukeboxPlayableComponent getJukeboxPlayable();
    void setJukeboxPlayable(org.bukkit.inventory.meta.components.JukeboxPlayableComponent p0);
    boolean hasAttributeModifiers();
    com.google.common.collect.Multimap<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier> getAttributeModifiers();
    com.google.common.collect.Multimap<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier> getAttributeModifiers(org.bukkit.inventory.EquipmentSlot p0);
    java.util.Collection<org.bukkit.attribute.AttributeModifier> getAttributeModifiers(org.bukkit.attribute.Attribute p0);
    boolean addAttributeModifier(org.bukkit.attribute.Attribute p0, org.bukkit.attribute.AttributeModifier p1);
    void setAttributeModifiers(com.google.common.collect.Multimap<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier> p0);
    boolean removeAttributeModifier(org.bukkit.attribute.Attribute p0);
    boolean removeAttributeModifier(org.bukkit.inventory.EquipmentSlot p0);
    boolean removeAttributeModifier(org.bukkit.attribute.Attribute p0, org.bukkit.attribute.AttributeModifier p1);
    java.lang.String getAsString();
    java.lang.String getAsComponentString();
    org.bukkit.inventory.meta.tags.CustomItemTagContainer getCustomTagContainer();
    void setVersion(int p0);
    org.bukkit.inventory.meta.ItemMeta clone();
    java.util.Set<org.bukkit.Material> getCanDestroy();
    void setCanDestroy(java.util.Set<org.bukkit.Material> p0);
    java.util.Set<org.bukkit.Material> getCanPlaceOn();
    void setCanPlaceOn(java.util.Set<org.bukkit.Material> p0);
    java.util.Set<com.destroystokyo.paper.Namespaced> getDestroyableKeys();
    void setDestroyableKeys(java.util.Collection<com.destroystokyo.paper.Namespaced> p0);
    java.util.Set<com.destroystokyo.paper.Namespaced> getPlaceableKeys();
    void setPlaceableKeys(java.util.Collection<com.destroystokyo.paper.Namespaced> p0);
    boolean hasPlaceableKeys();
    boolean hasDestroyableKeys();
}
