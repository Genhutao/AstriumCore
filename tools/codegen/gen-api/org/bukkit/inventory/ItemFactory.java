package org.bukkit.inventory;

public interface ItemFactory {
    org.bukkit.inventory.meta.ItemMeta getItemMeta(org.bukkit.Material p0);
    boolean isApplicable(org.bukkit.inventory.meta.ItemMeta p0, org.bukkit.inventory.ItemStack p1) throws java.lang.IllegalArgumentException;
    boolean isApplicable(org.bukkit.inventory.meta.ItemMeta p0, org.bukkit.Material p1) throws java.lang.IllegalArgumentException;
    boolean equals(org.bukkit.inventory.meta.ItemMeta p0, org.bukkit.inventory.meta.ItemMeta p1) throws java.lang.IllegalArgumentException;
    org.bukkit.inventory.meta.ItemMeta asMetaFor(org.bukkit.inventory.meta.ItemMeta p0, org.bukkit.inventory.ItemStack p1) throws java.lang.IllegalArgumentException;
    org.bukkit.inventory.meta.ItemMeta asMetaFor(org.bukkit.inventory.meta.ItemMeta p0, org.bukkit.Material p1) throws java.lang.IllegalArgumentException;
    org.bukkit.Color getDefaultLeatherColor();
    org.bukkit.inventory.ItemStack createItemStack(java.lang.String p0) throws java.lang.IllegalArgumentException;
    org.bukkit.Material getSpawnEgg(org.bukkit.entity.EntityType p0);
    org.bukkit.inventory.ItemStack enchantItem(org.bukkit.entity.Entity p0, org.bukkit.inventory.ItemStack p1, int p2, boolean p3);
    org.bukkit.inventory.ItemStack enchantItem(org.bukkit.World p0, org.bukkit.inventory.ItemStack p1, int p2, boolean p3);
    org.bukkit.inventory.ItemStack enchantItem(org.bukkit.inventory.ItemStack p0, int p1, boolean p2);
    net.kyori.adventure.text.event.HoverEvent<net.kyori.adventure.text.event.HoverEvent.ShowItem> asHoverEvent(org.bukkit.inventory.ItemStack p0, java.util.function.UnaryOperator<net.kyori.adventure.text.event.HoverEvent.ShowItem> p1);
    net.kyori.adventure.text.Component displayName(org.bukkit.inventory.ItemStack p0);
    java.lang.String getI18NDisplayName(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack ensureServerConversions(org.bukkit.inventory.ItemStack p0);
    net.md_5.bungee.api.chat.hover.content.Content hoverContentOf(org.bukkit.inventory.ItemStack p0);
    net.md_5.bungee.api.chat.hover.content.Content hoverContentOf(org.bukkit.entity.Entity p0);
    net.md_5.bungee.api.chat.hover.content.Content hoverContentOf(org.bukkit.entity.Entity p0, java.lang.String p1);
    net.md_5.bungee.api.chat.hover.content.Content hoverContentOf(org.bukkit.entity.Entity p0, net.md_5.bungee.api.chat.BaseComponent p1);
    net.md_5.bungee.api.chat.hover.content.Content hoverContentOf(org.bukkit.entity.Entity p0, net.md_5.bungee.api.chat.BaseComponent[] p1);
    org.bukkit.inventory.ItemStack enchantWithLevels(org.bukkit.inventory.ItemStack p0, int p1, boolean p2, java.util.Random p3);
    org.bukkit.inventory.ItemStack enchantWithLevels(org.bukkit.inventory.ItemStack p0, int p1, io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.enchantments.Enchantment> p2, java.util.Random p3);
}
