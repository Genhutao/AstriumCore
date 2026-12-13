package io.papermc.paper.registry.data;

public interface EnchantmentRegistryEntry {
    net.kyori.adventure.text.Component description();
    io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.inventory.ItemType> supportedItems();
    io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.inventory.ItemType> primaryItems();
    int weight();
    int maxLevel();
    io.papermc.paper.registry.data.EnchantmentRegistryEntry.EnchantmentCost minimumCost();
    io.papermc.paper.registry.data.EnchantmentRegistryEntry.EnchantmentCost maximumCost();
    int anvilCost();
    java.util.List<org.bukkit.inventory.EquipmentSlotGroup> activeSlots();
    io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.enchantments.Enchantment> exclusiveWith();
    public interface EnchantmentCost {
        int baseCost();
        int additionalPerLevelCost();
        static io.papermc.paper.registry.data.EnchantmentRegistryEntry.EnchantmentCost of(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    }
    public interface Builder extends io.papermc.paper.registry.data.EnchantmentRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.enchantments.Enchantment> {
        io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder description(net.kyori.adventure.text.Component p0);
        io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder supportedItems(io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.inventory.ItemType> p0);
        io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder primaryItems(io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.inventory.ItemType> p0);
        io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder weight(int p0);
        io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder maxLevel(int p0);
        io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder minimumCost(io.papermc.paper.registry.data.EnchantmentRegistryEntry.EnchantmentCost p0);
        io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder maximumCost(io.papermc.paper.registry.data.EnchantmentRegistryEntry.EnchantmentCost p0);
        io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder anvilCost(int p0);
        default io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder activeSlots(org.bukkit.inventory.EquipmentSlotGroup[] p0) { throw new UnsupportedOperationException("stub"); }
        io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder activeSlots(java.lang.Iterable<org.bukkit.inventory.EquipmentSlotGroup> p0);
        io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder exclusiveWith(io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.enchantments.Enchantment> p0);
    }
}
