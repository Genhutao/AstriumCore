package org.bukkit;

public interface UnsafeValues {
    net.kyori.adventure.text.flattener.ComponentFlattener componentFlattener();
    net.kyori.adventure.text.serializer.plain.PlainComponentSerializer plainComponentSerializer();
    net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer plainTextSerializer();
    net.kyori.adventure.text.serializer.gson.GsonComponentSerializer gsonComponentSerializer();
    net.kyori.adventure.text.serializer.gson.GsonComponentSerializer colorDownsamplingGsonComponentSerializer();
    net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer legacyComponentSerializer();
    net.kyori.adventure.text.Component resolveWithContext(net.kyori.adventure.text.Component p0, org.bukkit.command.CommandSender p1, org.bukkit.entity.Entity p2, boolean p3) throws java.io.IOException;
    org.bukkit.Material toLegacy(org.bukkit.Material p0);
    org.bukkit.Material fromLegacy(org.bukkit.Material p0);
    org.bukkit.Material fromLegacy(org.bukkit.material.MaterialData p0);
    org.bukkit.Material fromLegacy(org.bukkit.material.MaterialData p0, boolean p1);
    org.bukkit.block.data.BlockData fromLegacy(org.bukkit.Material p0, byte p1);
    org.bukkit.Material getMaterial(java.lang.String p0, int p1);
    int getDataVersion();
    org.bukkit.inventory.ItemStack modifyItemStack(org.bukkit.inventory.ItemStack p0, java.lang.String p1);
    void checkSupported(org.bukkit.plugin.PluginDescriptionFile p0) throws org.bukkit.plugin.InvalidPluginException;
    byte[] processClass(org.bukkit.plugin.PluginDescriptionFile p0, java.lang.String p1, byte[] p2);
    org.bukkit.advancement.Advancement loadAdvancement(org.bukkit.NamespacedKey p0, java.lang.String p1);
    boolean removeAdvancement(org.bukkit.NamespacedKey p0);
    com.google.common.collect.Multimap<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier> getDefaultAttributeModifiers(org.bukkit.Material p0, org.bukkit.inventory.EquipmentSlot p1);
    org.bukkit.inventory.CreativeCategory getCreativeCategory(org.bukkit.Material p0);
    java.lang.String getBlockTranslationKey(org.bukkit.Material p0);
    java.lang.String getItemTranslationKey(org.bukkit.Material p0);
    java.lang.String getTranslationKey(org.bukkit.entity.EntityType p0);
    java.lang.String getTranslationKey(org.bukkit.inventory.ItemStack p0);
    java.lang.String getTranslationKey(org.bukkit.attribute.Attribute p0);
    org.bukkit.potion.PotionType.InternalPotionData getInternalPotionData(org.bukkit.NamespacedKey p0);
    org.bukkit.damage.DamageSource.Builder createDamageSourceBuilder(org.bukkit.damage.DamageType p0);
    java.lang.String get(java.lang.Class<?> p0, java.lang.String p1);
    <B extends org.bukkit.Keyed> B get(io.papermc.paper.registry.RegistryKey<B> p0, org.bukkit.NamespacedKey p1);
    boolean isSupportedApiVersion(java.lang.String p0);
    static boolean isLegacyPlugin(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    default com.destroystokyo.paper.util.VersionFetcher getVersionFetcher() { throw new UnsupportedOperationException("stub"); }
    byte[] serializeItem(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack deserializeItem(byte[] p0);
    com.google.gson.JsonObject serializeItemAsJson(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack deserializeItemFromJson(com.google.gson.JsonObject p0) throws java.lang.IllegalArgumentException;
    default byte[] serializeEntity(org.bukkit.entity.Entity p0) { throw new UnsupportedOperationException("stub"); }
    byte[] serializeEntity(org.bukkit.entity.Entity p0, io.papermc.paper.entity.EntitySerializationFlag[] p1);
    default org.bukkit.entity.Entity deserializeEntity(byte[] p0, org.bukkit.World p1) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.entity.Entity deserializeEntity(byte[] p0, org.bukkit.World p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.entity.Entity deserializeEntity(byte[] p0, org.bukkit.World p1, boolean p2, boolean p3);
    int nextEntityId();
    java.lang.String getMainLevelName();
    int getProtocolVersion();
    boolean isValidRepairItemStack(org.bukkit.inventory.ItemStack p0, org.bukkit.inventory.ItemStack p1);
    boolean hasDefaultEntityAttributes(org.bukkit.NamespacedKey p0);
    org.bukkit.attribute.Attributable getDefaultEntityAttributes(org.bukkit.NamespacedKey p0);
    org.bukkit.NamespacedKey getBiomeKey(org.bukkit.RegionAccessor p0, int p1, int p2, int p3);
    void setBiomeKey(org.bukkit.RegionAccessor p0, int p1, int p2, int p3, org.bukkit.NamespacedKey p4);
    java.lang.String getStatisticCriteriaKey(org.bukkit.Statistic p0);
    org.bukkit.Color getSpawnEggLayerColor(org.bukkit.entity.EntityType p0, int p1);
    io.papermc.paper.plugin.lifecycle.event.LifecycleEventManager<org.bukkit.plugin.Plugin> createPluginLifecycleEventManager(org.bukkit.plugin.java.JavaPlugin p0, java.util.function.BooleanSupplier p1);
    java.util.List<net.kyori.adventure.text.Component> computeTooltipLines(org.bukkit.inventory.ItemStack p0, io.papermc.paper.inventory.tooltip.TooltipContext p1, org.bukkit.entity.Player p2);
    org.bukkit.inventory.ItemStack createEmptyStack();
    java.util.Map<java.lang.String, java.lang.Object> serializeStack(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack deserializeStack(java.util.Map<java.lang.String, java.lang.Object> p0);
    org.bukkit.inventory.ItemStack deserializeItemHover(net.kyori.adventure.text.event.HoverEvent.ShowItem p0);
}
