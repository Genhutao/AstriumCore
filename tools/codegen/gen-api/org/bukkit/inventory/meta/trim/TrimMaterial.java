package org.bukkit.inventory.meta.trim;

public interface TrimMaterial extends org.bukkit.Keyed, org.bukkit.Translatable {
    org.bukkit.inventory.meta.trim.TrimMaterial AMETHYST = null;
    org.bukkit.inventory.meta.trim.TrimMaterial COPPER = null;
    org.bukkit.inventory.meta.trim.TrimMaterial DIAMOND = null;
    org.bukkit.inventory.meta.trim.TrimMaterial EMERALD = null;
    org.bukkit.inventory.meta.trim.TrimMaterial GOLD = null;
    org.bukkit.inventory.meta.trim.TrimMaterial IRON = null;
    org.bukkit.inventory.meta.trim.TrimMaterial LAPIS = null;
    org.bukkit.inventory.meta.trim.TrimMaterial NETHERITE = null;
    org.bukkit.inventory.meta.trim.TrimMaterial QUARTZ = null;
    org.bukkit.inventory.meta.trim.TrimMaterial REDSTONE = null;
    org.bukkit.inventory.meta.trim.TrimMaterial RESIN = null;
    static org.bukkit.inventory.meta.trim.TrimMaterial getTrimMaterial(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    net.kyori.adventure.text.Component description();
    java.lang.String getTranslationKey();
    org.bukkit.NamespacedKey getKey();
    default net.kyori.adventure.key.Key key() { throw new UnsupportedOperationException("stub"); }
}
